package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRef;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.ExtractionStatus;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import dev.rabauer.quanta.backend.storage.TagLists;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import org.eclipse.microprofile.config.inject.ConfigProperty;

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

    /**
     * Version of the indexing recipe (prompts, chunking, normalisation). Files indexed with another version are
     * re-indexed automatically; bump it whenever the output of indexing changes.
     */
    public static final int INDEX_VERSION = 3;

    /** Maximum length of a stored summary. */
    static final int MAX_SUMMARY_CHARS = 300;
    static final int MAX_TAGS = 12;
    static final int MAX_RELATIONS = 5;

    @Inject
    ExtractionRepository extractionRepository;

    @Inject
    FileMetadataRepository fileMetadataRepository;

    @Inject
    EmbeddingService embeddingService;

    @Inject
    DocumentAnalysisService documentAnalysisService;

    /** Self reference (client proxy) so that background runs go through @ActivateRequestContext. */
    @Inject
    IndexingService self;

    @ConfigProperty(name = "quanta.indexing.enabled", defaultValue = "true")
    boolean enabled;

    /** Characters of the document handed to the summary/tag LLM call; must fit the chat model's num-ctx. */
    @ConfigProperty(name = "quanta.indexing.analysis-max-chars", defaultValue = "10000")
    int analysisMaxChars;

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
        if (existing.getIndexVersion() == null || existing.getIndexVersion() != INDEX_VERSION) {
            return true;
        }
        if (!ref.contentSha256().equals(existing.getContentSha256())) {
            return true;
        }
        return ref.textSha256() != null && existing.getIndexedTextSha256() != null
                && !ref.textSha256().equals(existing.getIndexedTextSha256());
    }

    /**
     * Pure selection logic.
     * <ul>
     *   <li>index: DONE/CONFLICT extraction rows whose source or text hash or index version differs from the one
     *       last indexed (all of them when forced)</li>
     *   <li>delete: metadata rows without an extraction row, or whose row is UNSUPPORTED/SKIPPED
     *       (FAILED rows keep their old metadata)</li>
     *   <li>rename: a to-be-deleted metadata row whose hash equals that of a to-be-indexed row that has no
     *       metadata yet is moved instead of being deleted and re-created</li>
     * </ul>
     */
    static Plan plan(Collection<ExtractionRef> extractions, Collection<FileMetadata> metadata) {
        return plan(extractions, metadata, false);
    }

    /** As {@link #plan(Collection, Collection)}; with {@code force} every indexable file is indexed again. */
    static Plan plan(Collection<ExtractionRef> extractions, Collection<FileMetadata> metadata, boolean force) {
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
            if (existing == null || force || needsIndexing(ref, existing)) {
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

    public StatusView status() {
        return new StatusView(enabled, running.get(), currentFile, done.get(), total.get(), startedAt, finishedAt,
                lastResult);
    }

    /** Runs the stage; returns null if another indexing run is already in progress. */
    public Result run() {
        return run(false);
    }

    /** Runs the stage, optionally re-indexing every file; returns null if a run is already in progress. */
    public Result run(boolean force) {
        if (!running.compareAndSet(false, true)) {
            LOG.debug("Indexing already in progress, skipping");
            return null;
        }
        return runClaimed(force);
    }

    /** Starts a run in a background thread; false if one is already in progress or indexing is disabled. */
    public boolean startAsync(boolean force) {
        if (!enabled || !running.compareAndSet(false, true)) {
            return false;
        }
        Thread.ofPlatform().name("quanta-indexing").daemon().start(() -> {
            try {
                self.runClaimed(force);
            } catch (RuntimeException e) {
                LOG.error("Indexing run failed", e);
            }
        });
        return true;
    }

    /**
     * Public (and invoked via {@link #self}) so the interceptor applies: a manually started run executes on a plain
     * platform thread, where no request context exists.
     */
    @ActivateRequestContext
    public Result runClaimed(boolean force) {
        startedAt = Instant.now();
        done.set(0);
        total.set(0);
        Result result = null;
        try {
            result = doRun(force);
            return result;
        } finally {
            currentFile = null;
            finishedAt = Instant.now();
            lastResult = result;
            running.set(false);
        }
    }

    private Result doRun(boolean force) {
        Plan plan = plan(extractionRepository.listRefs(), fileMetadataRepository.listAll(), force);
        LOG.infof("Indexing run%s: %d to index, %d renamed, %d to delete", force ? " (forced)" : "",
                plan.toIndex().size(), plan.renames().size(), plan.toDelete().size());
        int indexed = 0, renamed = 0, deleted = 0, failed = 0, skipped = 0;
        total.set(plan.toDelete().size() + plan.renames().size() + plan.toIndex().size());

        for (String path : plan.toDelete()) {
            try {
                FileMetadata meta = fileMetadataRepository.findById(path);
                if (meta != null) {
                    embeddingService.removeFile(path);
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
     * Rename handling: the metadata row (summary, tags, relations) is moved to the new path without calling the
     * LLM. The chunks are replaced, because they carry the path in their metadata.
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
        embeddingService.removeFile(rename.oldPath());
        embeddingService.indexFile(ref.sourcePath(), extraction.text);
        LOG.infof("Index entry moved: %s -> %s", rename.oldPath(), ref.sourcePath());
        return true;
    }

    private boolean indexFile(ExtractionRef ref) {
        Extraction extraction = extractionRepository.findById(ref.sourcePath());
        if (extraction == null || extraction.text == null || extraction.text.isBlank()) {
            LOG.debugf("No text to index for %s", ref.sourcePath());
            return false;
        }
        LOG.infof("Indexing %s", ref.sourcePath());

        fileMetadataRepository.ensure(ref.sourcePath());
        Analysis analysis = analyze(ref.sourcePath(), extraction.text);
        // Replaces all previous chunks of the path, so a changed file never keeps stale vectors.
        int chunks = embeddingService.indexFile(ref.sourcePath(), extraction.text);
        LOG.debugf("Stored %d chunk(s) for %s", chunks, ref.sourcePath());
        fileMetadataRepository.markIndexed(ref.sourcePath(), extraction.contentSha256, extraction.textSha256,
                extraction.sourceLastModified, analysis.summary(), analysis.tags(), analysis.relations(),
                INDEX_VERSION);
        return true;
    }

    /** Cleaned-up result of the analysis; every field may be null if the model produced nothing usable. */
    record Analysis(String summary, String tags, String relations) {
    }

    /** Asks the LLM once (twice on failure); a file without usable analysis is still indexed for search. */
    Analysis analyze(String path, String text) {
        String input = Chunker.stripPageMarkers(text).strip();
        if (input.length() > analysisMaxChars) {
            input = input.substring(0, analysisMaxChars);
        }
        RuntimeException failure = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                DocumentAnalysisService.DocumentAnalysis raw = documentAnalysisService.analyze(input);
                if (raw != null) {
                    return new Analysis(cleanSummary(raw.summary()),
                            TagLists.join(TagLists.clean(raw.tags(), MAX_TAGS, true)),
                            TagLists.join(TagLists.clean(raw.relations(), MAX_RELATIONS, false)));
                }
            } catch (RuntimeException e) {
                failure = e;
            }
        }
        LOG.warnf(failure, "No usable summary/tags for %s; indexing it without them", path);
        return new Analysis(null, null, null);
    }

    /** Plain text of at most {@link #MAX_SUMMARY_CHARS} characters, cut at a word boundary. */
    static String cleanSummary(String summary) {
        if (summary == null) {
            return null;
        }
        String s = summary.replaceAll("[*_`#>]+", "").replaceAll("\\s+", " ").strip();
        if (s.length() > MAX_SUMMARY_CHARS) {
            s = s.substring(0, MAX_SUMMARY_CHARS);
            int space = s.lastIndexOf(' ');
            if (space > MAX_SUMMARY_CHARS / 2) {
                s = s.substring(0, space);
            }
            s = s.strip();
        }
        return s.isEmpty() ? null : s;
    }
}
