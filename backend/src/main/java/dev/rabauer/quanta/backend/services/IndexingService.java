package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRef;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.ExtractionStatus;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The indexing stage: summary, tags/relations and embeddings, computed from the text stored by the
 * extraction stage (no Tika here). Requires extraction rows; see {@link #plan}.
 */
@ApplicationScoped
public class IndexingService {

    private static final Logger LOG = Logger.getLogger(IndexingService.class);

    /** Maximum number of characters handed to the summarizer, tag service and embedding model. */
    public static final int MAX_TEXT_CHARS = 12_000;

    @Inject
    ExtractionRepository extractionRepository;

    @Inject
    FileMetadataRepository fileMetadataRepository;

    @Inject
    EmbeddingService embeddingService;

    @Inject
    SummarizerService summarizerService;

    @Inject
    TagAndRelationService tagAndRelationService;

    @ConfigProperty(name = "quanta.indexing.enabled", defaultValue = "true")
    boolean enabled;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicInteger total = new AtomicInteger();
    private volatile String currentFile;
    private volatile Instant startedAt;
    private volatile Instant finishedAt;
    private volatile Result lastResult;

    /**
     * Progress snapshot returned by {@code GET /indexing/status}. {@code total} counts all planned steps
     * (deletions, renames, files to index); it is 0 while the run is still planning.
     */
    public record StatusView(boolean enabled, boolean running, String currentFile, int done, int total,
                             Instant startedAt, Instant finishedAt, Result lastResult) {
    }

    /** A source whose metadata row (and embedding) moves to a new path without re-summarizing. */
    public record Rename(String oldPath, ExtractionRef target) {
    }

    /** What an indexing run has to do. */
    public record Plan(List<ExtractionRef> toIndex, List<Rename> renames, List<String> toDelete) {
    }

    /** Counts of one indexing run. */
    public record Result(int indexed, int renamed, int deleted, int failed, int skipped) {
    }

    private static boolean isIndexable(ExtractionRef ref) {
        return ref.contentSha256() != null
                && (ref.status() == ExtractionStatus.DONE || ref.status() == ExtractionStatus.CONFLICT);
    }

    /**
     * Keyed on the indexed text (so manual edits of the output are re-indexed); falls back to the source hash
     * while either text hash is unknown (rows from older versions), which avoids a mass re-index on upgrade.
     */
    private static boolean needsIndexing(ExtractionRef ref, FileMetadata existing) {
        if (!ref.contentSha256().equals(existing.getContentSha256())) {
            return true;
        }
        return ref.textSha256() != null && existing.getIndexedTextSha256() != null
                && !ref.textSha256().equals(existing.getIndexedTextSha256());
    }

    /**
     * Pure selection logic.
     * <ul>
     *   <li>index: DONE/CONFLICT extraction rows whose source or text hash differs from the one last indexed</li>
     *   <li>delete: metadata rows without an extraction row, or whose row is UNSUPPORTED/SKIPPED
     *       (FAILED rows keep their old metadata)</li>
     *   <li>rename: a to-be-deleted metadata row whose hash equals that of a to-be-indexed row that has no
     *       metadata yet is moved instead of being deleted and re-created</li>
     * </ul>
     */
    static Plan plan(Collection<ExtractionRef> extractions, Collection<FileMetadata> metadata) {
        Map<String, ExtractionRef> bySource = new HashMap<>();
        for (ExtractionRef ref : extractions) {
            bySource.put(ref.sourcePath(), ref);
        }
        Map<String, FileMetadata> metaByPath = new HashMap<>();
        for (FileMetadata m : metadata) {
            metaByPath.put(m.getPath(), m);
        }

        List<ExtractionRef> toIndex = new ArrayList<>();
        for (ExtractionRef ref : extractions) {
            if (!isIndexable(ref)) {
                continue;
            }
            FileMetadata existing = metaByPath.get(ref.sourcePath());
            if (existing == null || needsIndexing(ref, existing)) {
                toIndex.add(ref);
            }
        }

        List<FileMetadata> orphans = new ArrayList<>();
        for (FileMetadata m : metadata) {
            ExtractionRef ref = bySource.get(m.getPath());
            boolean gone = ref == null
                    || ref.status() == ExtractionStatus.UNSUPPORTED || ref.status() == ExtractionStatus.SKIPPED;
            if (gone) {
                orphans.add(m);
            }
        }

        Map<String, FileMetadata> orphanByHash = new HashMap<>();
        for (FileMetadata m : orphans) {
            if (m.getContentSha256() != null) {
                orphanByHash.putIfAbsent(m.getContentSha256(), m);
            }
        }
        List<Rename> renames = new ArrayList<>();
        Set<String> renamedFrom = new HashSet<>();
        List<ExtractionRef> remainingToIndex = new ArrayList<>();
        for (ExtractionRef ref : toIndex) {
            FileMetadata candidate = metaByPath.containsKey(ref.sourcePath()) ? null
                    : orphanByHash.get(ref.contentSha256());
            if (candidate != null && renamedFrom.add(candidate.getPath())) {
                renames.add(new Rename(candidate.getPath(), ref));
            } else {
                remainingToIndex.add(ref);
            }
        }

        List<String> toDelete = orphans.stream().map(FileMetadata::getPath)
                .filter(p -> !renamedFrom.contains(p)).toList();
        return new Plan(remainingToIndex, renames, toDelete);
    }

    static String truncate(String text) {
        return text.length() <= MAX_TEXT_CHARS ? text : text.substring(0, MAX_TEXT_CHARS);
    }

    public boolean isRunning() {
        return running.get();
    }

    public StatusView status() {
        return new StatusView(enabled, running.get(), currentFile, done.get(), total.get(), startedAt, finishedAt,
                lastResult);
    }

    /** Runs the stage; returns null if another indexing run is already in progress. */
    public Result run() {
        if (!running.compareAndSet(false, true)) {
            LOG.debug("Indexing already in progress, skipping");
            return null;
        }
        startedAt = Instant.now();
        done.set(0);
        total.set(0);
        Result result = null;
        try {
            result = doRun();
            return result;
        } finally {
            currentFile = null;
            finishedAt = Instant.now();
            lastResult = result;
            running.set(false);
        }
    }

    private Result doRun() {
        Plan plan = plan(extractionRepository.listRefs(), fileMetadataRepository.listAll());
        LOG.infof("Indexing run: %d to index, %d renamed, %d to delete",
                plan.toIndex().size(), plan.renames().size(), plan.toDelete().size());
        int indexed = 0, renamed = 0, deleted = 0, failed = 0, skipped = 0;
        total.set(plan.toDelete().size() + plan.renames().size() + plan.toIndex().size());

        for (String path : plan.toDelete()) {
            try {
                FileMetadata meta = fileMetadataRepository.findById(path);
                if (meta != null) {
                    embeddingService.removeEmbedding(meta.getVectorUUID());
                    fileMetadataRepository.deleteByPath(path);
                    deleted++;
                    LOG.infof("Removed index entry of vanished file %s", path);
                }
            } catch (Exception e) {
                failed++;
                LOG.errorf(e, "Could not remove index entry of %s", path);
            } finally {
                done.incrementAndGet();
            }
        }

        for (Rename rename : plan.renames()) {
            currentFile = rename.target().sourcePath();
            try {
                if (rename(rename)) {
                    renamed++;
                } else {
                    skipped++;
                }
            } catch (Exception e) {
                failed++;
                LOG.errorf(e, "Could not move index entry %s -> %s", rename.oldPath(), rename.target().sourcePath());
            } finally {
                done.incrementAndGet();
            }
        }

        for (ExtractionRef ref : plan.toIndex()) {
            currentFile = ref.sourcePath();
            try {
                if (indexFile(ref)) {
                    indexed++;
                } else {
                    skipped++;
                }
            } catch (Exception e) {
                failed++;
                LOG.errorf(e, "Indexing failed for %s", ref.sourcePath());
            } finally {
                done.incrementAndGet();
            }
        }
        Result result = new Result(indexed, renamed, deleted, failed, skipped);
        LOG.infof("Indexing run finished: %s", result);
        return result;
    }

    /**
     * Rename handling: the metadata row (summary, tags, relations, vector UUID) is moved to the new
     * path without calling the LLM. The embedding is replaced, because its stored segment text is the path.
     */
    private boolean rename(Rename rename) {
        ExtractionRef ref = rename.target();
        Extraction extraction = extractionRepository.findById(ref.sourcePath());
        if (extraction == null || extraction.text == null || extraction.text.isBlank()) {
            return false;
        }
        FileMetadata moved = fileMetadataRepository.move(rename.oldPath(), ref.sourcePath(), ref.contentSha256(),
                extraction.textSha256, extraction.sourceLastModified);
        if (moved == null) {
            return false;
        }
        embeddingService.removeEmbedding(moved.getVectorUUID());
        embeddingService.embedFileWithContent(moved.getVectorUUID(), Path.of(ref.sourcePath()),
                truncate(extraction.text), moved.getSummary());
        LOG.infof("Index entry moved: %s -> %s", rename.oldPath(), ref.sourcePath());
        return true;
    }

    private boolean indexFile(ExtractionRef ref) {
        Extraction extraction = extractionRepository.findById(ref.sourcePath());
        if (extraction == null || extraction.text == null || extraction.text.isBlank()) {
            LOG.debugf("No text to index for %s", ref.sourcePath());
            return false;
        }
        String content = truncate(extraction.text);
        LOG.infof("Indexing %s", ref.sourcePath());

        FileMetadata metadata = fileMetadataRepository.ensure(ref.sourcePath());
        String summary = summarizerService.summarize(content);
        String tags = null;
        String relations = null;
        String analysis = tagAndRelationService.analyze(content);
        if (analysis != null) {
            tags = extractFromAnalysis(analysis, "Tags:");
            relations = extractFromAnalysis(analysis, "Relations:");
        }
        // Remove the previous embedding first so a changed file never ends up with two vectors.
        embeddingService.removeEmbedding(metadata.getVectorUUID());
        embeddingService.embedFileWithContent(metadata.getVectorUUID(), Path.of(ref.sourcePath()), content, summary);
        fileMetadataRepository.markIndexed(ref.sourcePath(), extraction.contentSha256, extraction.textSha256,
                extraction.sourceLastModified, summary, tags, relations);
        return true;
    }

    static String extractFromAnalysis(String analysis, String prefix) {
        for (String line : analysis.split("\n")) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return null;
    }
}
