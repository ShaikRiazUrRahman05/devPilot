package devPilot.backend.services.indexing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import devPilot.backend.entity.IndexStatus;
import devPilot.backend.entity.Repository;
import devPilot.backend.exceptions.BadRequestException;
import devPilot.backend.exceptions.NotFoundException;
import devPilot.backend.repository.RepositoryRepository;
import devPilot.backend.services.UserService;
import devPilot.backend.services.github.GitHubRateLimiter;
import devPilot.backend.services.github.GithubApiClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Indexes a GitHub repository into the vector store.
 *
 * Incremental by default: every file is tracked by its Git blob SHA, so a re-index only fetches and
 * embeds files that changed, deletes vectors of files that were removed, and leaves the rest alone.
 * A failure to store embeddings fails the whole run (status FAILED) instead of being skipped, so an
 * index is never reported READY when it is incomplete.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class IndexingService {

    static final int VECTOR_BATCH_SIZE = 32;
    private static final int PROGRESS_EVERY_N_FILES = 5;

    public enum Mode { FULL, INCREMENTAL }

    /** A file in the repository tree that passed the filter. */
    public record RepoFile(String path, String sha) {
    }

    /** What one indexing run did. */
    public record IndexRunResult(Mode mode, int filesTotal, int filesIndexed, int filesUnchanged,
            int filesRemoved, int filesFailed, int chunksAdded, int chunkCount, long durationMs) {
    }

    private final RepositoryRepository repositoryRepository;
    private final UserService userService;
    private final GithubApiClient gitHubApiClient;
    private final CodeFileFilter fileFilter;
    private final CodeChunker codeChunker;
    private final GitHubRateLimiter rateLimiter;
    private final VectorStore vectorStore;
    private final IndexedFileStore indexedFileStore;

    @Value("${app.indexing.max-file-bytes:102400}")
    private long maxFileBytes = 102400;

    public Repository startIndexing(UUID repoId, UUID userId) {
        Repository repo = repositoryRepository.findByIdAndUserId(repoId, userId)
                .orElseThrow(() -> new NotFoundException("Repository not found"));

        if (repo.getIndexStatus() == IndexStatus.INDEXING) {
            throw new BadRequestException("Repository is already being indexed");
        }

        repo.setIndexStatus(IndexStatus.INDEXING);
        repo.setFilesProcessed(0);
        repo.setFilesTotal(0);
        repo.setErrorMessage(null);
        repo.setUpdatedAt(Instant.now());
        return repositoryRepository.save(repo);
    }

    @Async("indexingExecutor")
    public void indexAsync(UUID repoId, UUID userId, boolean full) {
        try {
            runIndex(repoId, userId, full);
        } catch (Exception ex) {
            log.error("Indexing failed for repo {}", repoId, ex);
            markFailed(repoId, ex.getMessage());
        }
    }

    /** Runs one indexing pass synchronously. Package-visible for tests. */
    IndexRunResult runIndex(UUID repoId, UUID userId, boolean full) {
        long started = System.nanoTime();
        Repository repo = repositoryRepository.findById(repoId)
                .orElseThrow(() -> new NotFoundException("Repository not found"));
        String token = userService.decryptAccessToken(userService.requiredById(userId));
        String repoKey = repoId.toString();

        List<RepoFile> files = listIndexableFiles(gitHubApiClient.getRepoTree(
                token, repo.getOwner(), repo.getName(), repo.getDefaultBranch()));

        Map<String, String> indexed = full ? Map.of() : indexedFileStore.indexedFileShas(repoKey);
        boolean incremental = !full && !indexed.isEmpty();
        if (!incremental) {
            indexedFileStore.deleteRepository(repoKey);
        }
        Mode mode = incremental ? Mode.INCREMENTAL : Mode.FULL;

        // Files whose vectors exist but which are no longer in the repository (or no longer eligible).
        Set<String> currentPaths = files.stream().map(RepoFile::path).collect(Collectors.toSet());
        int removed = 0;
        if (incremental) {
            for (String path : indexed.keySet()) {
                if (!currentPaths.contains(path)) {
                    indexedFileStore.deleteFile(repoKey, path);
                    removed++;
                }
            }
        }

        List<RepoFile> toIndex = new ArrayList<>();
        int unchanged = 0;
        for (RepoFile f : files) {
            String previous = incremental ? indexed.get(f.path()) : null;
            if (previous != null && f.sha() != null && Objects.equals(previous, f.sha())) {
                unchanged++;
            } else {
                toIndex.add(f);
            }
        }

        updateProgress(repoId, files.size(), unchanged);

        List<Document> batch = new ArrayList<>();
        int processed = 0;
        int failed = 0;
        int chunksAdded = 0;
        for (RepoFile f : toIndex) {
            String content;
            try {
                content = gitHubApiClient.getFileContent(token, repo.getOwner(), repo.getName(), f.path());
            } catch (Exception ex) {
                // A single unreadable file (binary, permissions, transient GitHub error) is skipped and counted.
                log.warn("Skipping file {} in {}: {}", f.path(), repo.getFullName(), ex.getMessage());
                failed++;
                processed++;
                continue;
            } finally {
                rateLimiter.pause();
            }

            if (incremental && indexed.containsKey(f.path())) {
                indexedFileStore.deleteFile(repoKey, f.path()); // replace the old version of a changed file
            }
            List<Document> chunks = codeChunker.chunkFile(repoKey, f.path(), content, f.sha());
            batch.addAll(chunks);
            chunksAdded += chunks.size();
            if (batch.size() >= VECTOR_BATCH_SIZE) {
                storeBatch(batch); // throws: embedding/storage failures fail the whole run
            }

            processed++;
            if (processed % PROGRESS_EVERY_N_FILES == 0) {
                updateProgress(repoId, files.size(), unchanged + processed);
            }
        }
        storeBatch(batch);

        if (!toIndex.isEmpty() && failed == toIndex.size()) {
            throw new IllegalStateException("Could not read any of the " + failed + " files to index");
        }

        int chunkCount = indexedFileStore.countChunks(repoKey);
        long durationMs = (System.nanoTime() - started) / 1_000_000;
        IndexRunResult result = new IndexRunResult(mode, files.size(), toIndex.size() - failed, unchanged,
                removed, failed, chunksAdded, chunkCount, durationMs);
        markReady(repoId, result);
        log.info("Indexed {} ({}): {} indexed, {} unchanged, {} removed, {} failed, {} chunks in {} ms",
                repo.getFullName(), mode, result.filesIndexed(), unchanged, removed, failed, chunkCount, durationMs);
        return result;
    }

    private void storeBatch(List<Document> batch) {
        if (batch.isEmpty()) {
            return;
        }
        try {
            vectorStore.add(List.copyOf(batch));
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Failed to store embeddings: " + ex.getMessage(), ex);
        }
        batch.clear();
    }

    @SuppressWarnings("unchecked")
    List<RepoFile> listIndexableFiles(Map<String, Object> tree) {
        if (tree == null || !(tree.get("tree") instanceof List<?>)) {
            return List.of();
        }
        List<Map<String, Object>> entries = (List<Map<String, Object>>) tree.get("tree");
        return entries.stream()
                .filter(entry -> "blob".equals(String.valueOf(entry.get("type"))))
                .filter(entry -> {
                    String path = String.valueOf(entry.get("path"));
                    long size = entry.get("size") instanceof Number n ? n.longValue() : 0L;
                    return fileFilter.isEligible(path, size, maxFileBytes);
                })
                .map(entry -> new RepoFile(String.valueOf(entry.get("path")),
                        entry.get("sha") != null ? String.valueOf(entry.get("sha")) : null))
                .toList();
    }

    private void updateProgress(UUID repoId, int total, int processed) {
        repositoryRepository.findById(repoId).ifPresent(repo -> {
            repo.setFilesTotal(total);
            repo.setFilesProcessed(processed);
            repo.setIndexStatus(IndexStatus.INDEXING);
            repo.setUpdatedAt(Instant.now());
            repositoryRepository.save(repo);
        });
    }

    private void markReady(UUID repoId, IndexRunResult r) {
        repositoryRepository.findById(repoId).ifPresent(repo -> {
            repo.setIndexStatus(IndexStatus.READY);
            repo.setFilesTotal(r.filesTotal());
            repo.setFilesProcessed(r.filesTotal());
            repo.setChunkCount(r.chunkCount());
            repo.setFilesUnchanged(r.filesUnchanged());
            repo.setFilesFailed(r.filesFailed());
            repo.setLastIndexMode(r.mode().name());
            repo.setLastIndexDurationMs(r.durationMs());
            repo.setIndexedAt(Instant.now());
            repo.setErrorMessage(r.filesFailed() > 0 ? r.filesFailed() + " file(s) could not be read and were skipped" : null);
            repo.setUpdatedAt(Instant.now());
            repositoryRepository.save(repo);
        });
    }

    void markFailed(UUID repoId, String message) {
        repositoryRepository.findById(repoId).ifPresent(repo -> {
            repo.setIndexStatus(IndexStatus.FAILED);
            repo.setErrorMessage(message != null && message.length() > 2000 ? message.substring(0, 2000) : message);
            repo.setUpdatedAt(Instant.now());
            repositoryRepository.save(repo);
        });
    }
}
