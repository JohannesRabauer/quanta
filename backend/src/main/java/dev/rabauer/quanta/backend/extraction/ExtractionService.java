package dev.rabauer.quanta.backend.extraction;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.util.NoSuchElementException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * The extraction stage: turns every supported file under the watched folder into a .quanta.txt
 * and stores the text in the {@code extraction} table. Resumable (one transaction per file),
 * newest files first.
 */
@ApplicationScoped
public class ExtractionService {

    private static final Logger LOG = Logger.getLogger(ExtractionService.class);
    private static final Duration FAILED_RETRY_AFTER = Duration.ofHours(24);

    @Inject
    ExtractionConfig config;

    @Inject
    ExtractionRepository repository;

    @Inject
    OutputWriter writer;

    @Inject
    DocumentExtractor extractor;

    @Inject
    Event<ExtractionRunFinished> runFinished;

    /** Self reference (client proxy) so that calls go through the CDI interceptors, e.g. @ActivateRequestContext. */
    @Inject
    ExtractionService self;

    @ConfigProperty(name = "quanta.filesystem.path")
    String filesystemPathToWatch;

    /** A second folder with sources (imported mail, added letters); see the inbox package. */
    @ConfigProperty(name = "quanta.inbox.path")
    Optional<String> inboxPath = Optional.empty();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicInteger total = new AtomicInteger();
    private volatile String currentFile;
    private volatile Instant startedAt;

    private record Candidate(Path path, long lastModified, long size) {
    }

    private enum Revalidation {UNCHANGED, UPDATED, OUTPUT_MISSING}

    /** Mutable state of one run. */
    private static final class Run {
        final OutputLocator locator;
        /** Serializes all access to this state; released only while a file is being extracted. */
        final ReentrantLock lock = new ReentrantLock();
        final Map<String, ExtractionRef> vanishedByHash = new HashMap<>();
        int extracted, unchanged, renamed, failed, conflicts, skipped, deleted, orphans, postponed;
        String visionUnavailable;
        boolean visionSucceeded;
        int consecutiveVisionUnavailable;
        /** Vision calls in a row that failed on the model side (per-file errors), across different files. */
        int consecutiveVisionFailures;

        Run(OutputLocator locator) {
            this.locator = locator;
        }
    }

    public boolean isEnabled() {
        return config.enabled();
    }

    /** Starts a run in a background thread; false if disabled or a run is already in progress. */
    public boolean startAsync() {
        if (!config.enabled() || !running.compareAndSet(false, true)) {
            return false;
        }
        Thread.ofPlatform().name("quanta-extraction").daemon().start(self::runLocked);
        return true;
    }

    /**
     * Runs the extraction synchronously. Returns empty if disabled or if another run is in progress.
     * After a completed run an {@link ExtractionRunFinished} event is fired.
     */
    public Optional<RunSummary> run() {
        if (!config.enabled() || !running.compareAndSet(false, true)) {
            return Optional.empty();
        }
        return Optional.of(runLocked());
    }

    public ExtractionStatusView status() {
        return new ExtractionStatusView(config.enabled(), running.get(), currentFile, done.get(), total.get(),
                startedAt, repository.countByStatus());
    }

    // ---------------------------------------------------------------- run

    /**
     * Public (and invoked via {@link #self}) so the interceptor applies: manual runs execute on a plain
     * platform thread, where neither a request context nor a transaction exists. The context also covers
     * the synchronous {@link ExtractionRunFinished} observers (e.g. indexing).
     */
    @ActivateRequestContext
    public RunSummary runLocked() {
        Instant start = Instant.now();
        startedAt = start;
        done.set(0);
        total.set(0);
        RunSummary summary;
        try {
            summary = doRun(start);
        } catch (Exception e) {
            LOG.error("Extraction run aborted", e);
            summary = new RunSummary(0, 0, 0, 0, 0, 0, 0, 0, 0, Duration.between(start, Instant.now()), e.toString(), false);
        } finally {
            currentFile = null;
            running.set(false);
        }
        LOG.infof("Extraction run finished: %s", summary);
        try {
            runFinished.fire(new ExtractionRunFinished(summary));
        } catch (RuntimeException e) {
            LOG.error("Observer of ExtractionRunFinished failed", e);
        }
        return summary;
    }

    private RunSummary doRun(Instant start) throws IOException {
        Path root = Paths.get(filesystemPathToWatch).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new IOException("Watched folder does not exist: " + root);
        }
        Run run = new Run(createLocator(root));
        if (run.locator.mirrorRoot() != null) {
            Files.createDirectories(run.locator.mirrorRoot());
        }

        List<Candidate> candidates = collectCandidates(run.locator);
        candidates.sort(Comparator.comparingLong(Candidate::lastModified).reversed());
        total.set(candidates.size());
        LOG.infof("Extraction run: %d candidate files under %s", candidates.size(), root);

        for (ExtractionRef ref : repository.listRefs()) {
            if (ref.contentSha256() != null && !Files.exists(Path.of(ref.sourcePath()))
                    && (ref.status() == ExtractionStatus.DONE || ref.status() == ExtractionStatus.CONFLICT)) {
                run.vanishedByHash.putIfAbsent(ref.contentSha256(), ref);
            }
        }

        int threads = config.concurrency();
        if (threads <= 1) {
            for (Candidate candidate : candidates) {
                handle(candidate, run);
            }
        } else {
            LOG.infof("Extracting with %d files in parallel", threads);
            ExecutorService pool = Executors.newFixedThreadPool(threads,
                    Thread.ofPlatform().name("quanta-extract-", 1).daemon().factory());
            try {
                for (Candidate candidate : candidates) {
                    pool.execute(() -> handle(candidate, run));
                }
            } finally {
                pool.shutdown();
            }
            try {
                while (!pool.awaitTermination(1, TimeUnit.MINUTES)) {
                    LOG.debugf("Extraction in progress: %d/%d", done.get(), total.get());
                }
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
                throw new IOException("Extraction interrupted", e);
            }
        }

        currentFile = null;
        if (run.visionUnavailable != null) {
            LOG.warnf("Vision model unavailable: %s; %d files postponed to next run", run.visionUnavailable,
                    run.postponed);
        }
        boolean deletionsSkipped = sync(run, candidates);
        return new RunSummary(run.extracted, run.unchanged, run.renamed, run.failed, run.conflicts, run.skipped,
                run.deleted, run.orphans, run.postponed, Duration.between(start, Instant.now()), null, deletionsSkipped);
    }

    /**
     * Processes one file. Holds {@code run.lock} so all state of the run is touched by one thread at a time; the
     * lock is released only around the slow extraction itself (see {@link #extractAndWrite}).
     */
    private void handle(Candidate candidate, Run run) {
        run.lock.lock();
        try {
            currentFile = candidate.path().toString();
            try {
                process(candidate, run);
            } catch (VisionUnavailableException e) {
                run.consecutiveVisionUnavailable++;
                // Ollama answers some per-file problems with HTTP 500: after an earlier success, a single
                // "unavailable" error is treated as a file failure; two in a row mean the service is down.
                int threshold = run.visionSucceeded ? 2 : 1;
                if (run.consecutiveVisionUnavailable >= threshold) {
                    if (run.visionUnavailable == null) {
                        run.visionUnavailable = e.getMessage();
                        LOG.infof("Vision model unavailable (%s); postponing remaining image/PDF files",
                                e.getMessage());
                    }
                    run.postponed++;
                } else {
                    LOG.errorf(e, "Vision call failed for %s", candidate.path());
                    recordFailure(candidate, run.locator, e);
                    run.failed++;
                }
            } catch (VisionModelErrorException e) {
                // The model service answered, but failed on this file (e.g. looping output): a per-file failure.
                LOG.errorf("Vision model failed for %s: %s", candidate.path(), e.getMessage());
                recordFailure(candidate, run.locator, e);
                run.failed++;
                run.consecutiveVisionFailures++;
                int maxFailures = config.visionMaxConsecutiveFailures();
                if (maxFailures > 0 && run.consecutiveVisionFailures >= maxFailures && run.visionUnavailable == null) {
                    run.visionUnavailable = run.consecutiveVisionFailures
                            + " consecutive vision failures on different files (last: " + e.getMessage() + ")";
                    LOG.warnf("Vision model keeps failing (%s); postponing remaining image/PDF files",
                            run.visionUnavailable);
                }
            } catch (Exception e) {
                LOG.errorf(e, "Extraction failed for %s", candidate.path());
                recordFailure(candidate, run.locator, e);
                run.failed++;
            } finally {
                done.incrementAndGet();
            }
        } finally {
            run.lock.unlock();
        }
    }

    private OutputLocator createLocator(Path root) {
        Path mirror = config.mirrorPath().map(Paths::get).map(p -> p.toAbsolutePath().normalize()).orElse(null);
        if (config.outputMode() == OutputMode.MIRROR) {
            if (mirror == null) {
                throw new IllegalStateException("quanta.extraction.mirror-path is required in MIRROR mode");
            }
            if (root.startsWith(mirror)) {
                throw new IllegalStateException("quanta.extraction.mirror-path must not contain the watched folder");
            }
            if (mirror.startsWith(root)) {
                LOG.errorf("Configuration error: mirror folder %s lies inside the watched folder %s; it is ignored "
                        + "during scans, but it should be moved outside", mirror, root);
            }
        }
        return new OutputLocator(root, config.outputMode(), mirror, inbox(root, mirror));
    }

    /** The inbox if it has to be scanned separately; inside the watched folder it is found anyway. */
    private Path inbox(Path root, Path mirror) {
        Path inbox = inboxPath.map(String::strip).filter(p -> !p.isEmpty())
                .map(p -> Paths.get(p).toAbsolutePath().normalize()).orElse(null);
        if (inbox == null || inbox.startsWith(root)) {
            return null;
        }
        if (root.startsWith(inbox) || (mirror != null && (mirror.startsWith(inbox) || inbox.startsWith(mirror)))) {
            throw new IllegalStateException("quanta.inbox.path must not overlap with the watched folder or the mirror folder");
        }
        return inbox;
    }

    private List<Candidate> collectCandidates(OutputLocator locator) throws IOException {
        List<Candidate> candidates = new ArrayList<>();
        for (Path root : locator.sourceRoots()) {
            if (root.equals(locator.root()) || Files.isDirectory(root)) { // the inbox appears with its first file
                collectCandidates(root, locator.mirrorRoot(), candidates);
            }
        }
        return candidates;
    }

    private static void collectCandidates(Path root, Path mirror, List<Candidate> candidates) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return ExtractionRules.isIgnoredDirectory(dir, root, mirror)
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && !ExtractionRules.isIgnoredFile(file)) {
                    candidates.add(new Candidate(file, attrs.lastModifiedTime().toMillis(), attrs.size()));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                LOG.warnf("Cannot access %s: %s", file, exc.getMessage());
                return FileVisitResult.CONTINUE;
            }
        });
    }

    // ---------------------------------------------------------------- per file

    private void process(Candidate c, Run run) throws IOException {
        Path file = c.path();
        String key = file.toString();
        Extraction row = repository.findById(key);
        ExtractionRules.Kind kind = ExtractionRules.kindOf(file);

        if (kind == ExtractionRules.Kind.UNSUPPORTED) {
            markWithoutExtraction(row, c, run.locator, ExtractionStatus.UNSUPPORTED, null);
            run.skipped++;
            return;
        }
        if (ExtractionRules.isTooLarge(c.size(), config.maxFileSizeMb())) {
            markWithoutExtraction(row, c, run.locator, ExtractionStatus.SKIPPED,
                    "File is larger than " + config.maxFileSizeMb() + " MB");
            run.skipped++;
            return;
        }

        if (run.visionUnavailable != null && (kind == ExtractionRules.Kind.IMAGE || kind == ExtractionRules.Kind.PDF)
                && !(row != null && Objects.equals(row.sourceLastModified, c.lastModified()) && (isSettled(row) || (row.status == ExtractionStatus.FAILED && !retryDue(row))))) {
            run.postponed++;
            return;
        }

        if (row != null && Objects.equals(row.sourceLastModified, c.lastModified())) {
            // Same modification time as last time: trust it, no need to hash the file again.
            if (row.status == ExtractionStatus.FAILED && !retryDue(row)) {
                run.unchanged++;
                return;
            }
            if (isSettled(row) && finishUnchanged(row, run, false)) {
                return;
            }
        }

        String hash = Hashing.sha256(file);
        if (row != null && hash.equals(row.contentSha256) && isSettled(row)) {
            row.sourceLastModified = c.lastModified();
            if (finishUnchanged(row, run, true)) {
                return;
            }
        }

        if (row == null) {
            ExtractionRef moved = run.vanishedByHash.remove(hash);
            if (moved != null && tryRename(moved, c, hash, run)) {
                return;
            }
        }
        extractAndWrite(row, c, kind, hash, run);
    }

    private static boolean isSettled(Extraction row) {
        return row.status == ExtractionStatus.DONE || row.status == ExtractionStatus.CONFLICT;
    }

    private boolean retryDue(Extraction row) {
        // Password-protected PDFs: retry right away once passwords are configured (opening them fails fast).
        if (row.error != null && row.error.contains("InvalidPasswordException")
                && config.pdfPasswords().filter(p -> !p.isEmpty()).isPresent()) {
            return true;
        }
        // Rows written by older code when the model service was merely unavailable are retried right away.
        if (row.error != null && (row.error.contains("ModelNotFoundException") || row.error.contains("ConnectException")
                || isInfrastructureError(row.error))) {
            return true;
        }
        return row.extractedAt == null || row.extractedAt.plus(FAILED_RETRY_AFTER).isBefore(Instant.now());
    }

    /**
     * Error texts that stem from our own infrastructure (database connection lost, e.g. after the laptop slept),
     * not from the file: such FAILED rows (also those stored by older versions) are retried on the next run.
     */
    static boolean isInfrastructureError(String error) {
        return error.contains("DataAccessException") || error.contains("PSQLException")
                || error.contains("SQLException") || error.contains("SocketException");
    }

    /** Rows from older versions have text but no text hash; saving computes it. */
    static boolean needsTextHashBackfill(Extraction row) {
        return row.text != null && row.textSha256 == null;
    }

    /** Handles a source that did not change; returns false if its output is gone and it must be re-extracted. */
    private boolean finishUnchanged(Extraction row, Run run, boolean forceSave) throws IOException {
        Revalidation result = revalidate(row);
        if (result == Revalidation.OUTPUT_MISSING) {
            return false;
        }
        if (result == Revalidation.UPDATED || forceSave || needsTextHashBackfill(row)) {
            repository.save(row);
        }
        run.unchanged++;
        return true;
    }

    /** Picks up manual edits of the output; flags a missing output. */
    private Revalidation revalidate(Extraction row) throws IOException {
        if (row.outputPath == null) {
            return Revalidation.OUTPUT_MISSING;
        }
        OutputWriter.Inspection inspection = writer.inspect(Path.of(row.outputPath), row.writtenSha256);
        switch (inspection.state()) {
            case ABSENT:
                return Revalidation.OUTPUT_MISSING;
            case EDITED:
                String body = inspection.parsed().body();
                if (!body.equals(row.text)) {
                    LOG.infof("Output of %s was edited manually; using the edited text", row.sourcePath);
                    row.text = body;
                    return Revalidation.UPDATED;
                }
                return Revalidation.UNCHANGED;
            default:
                return Revalidation.UNCHANGED;
        }
    }

    /** Same content found at a new path while the old path is gone: move output and re-key, no re-extraction. */
    private boolean tryRename(ExtractionRef moved, Candidate c, String hash, Run run) throws IOException {
        Extraction old = repository.findById(moved.sourcePath());
        if (old == null || old.outputPath == null) {
            return false;
        }
        Path oldOutput = Path.of(old.outputPath);
        Path newOutput = run.locator.outputFor(c.path());
        if (Files.exists(newOutput)) {
            return false;
        }
        OutputWriter.Inspection inspection = writer.inspect(oldOutput, old.writtenSha256);
        String writtenSha = old.writtenSha256;
        switch (inspection.state()) {
            case UNMODIFIED -> {
                FrontMatter fm = inspection.parsed().frontMatter().withSource(run.locator.relativeSource(c.path()));
                writtenSha = writer.write(newOutput, fm, inspection.parsed().body());
                Files.deleteIfExists(oldOutput);
            }
            case EDITED, UNTRACKED -> {
                Files.createDirectories(newOutput.getParent());
                Files.move(oldOutput, newOutput);
            }
            default -> {
                return false;
            }
        }
        LOG.infof("Source moved: %s -> %s (no re-extraction)", old.sourcePath, c.path());
        String oldKey = old.sourcePath;
        old.sourcePath = c.path().toString();
        old.relativePath = run.locator.relativeSource(c.path());
        old.outputPath = newOutput.toString();
        old.writtenSha256 = writtenSha;
        old.contentSha256 = hash;
        old.sourceLastModified = c.lastModified();
        repository.rekey(oldKey, old);
        run.renamed++;
        return true;
    }

    private void extractAndWrite(Extraction row, Candidate c, ExtractionRules.Kind kind, String hash, Run run)
            throws IOException {
        extractAndWrite(row, c, kind, hash, run, null);
    }

    /**
     * Extracts one password-protected PDF with a password the user typed in (not configured, not stored, not
     * logged). The row must be a FAILED one whose error says the password was missing or wrong; a wrong password
     * throws {@link org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException} and leaves the row untouched.
     *
     * @throws NoSuchElementException if the path is unknown
     * @throws IllegalStateException  if the file is not waiting for a password
     */
    public void unlock(String sourcePath, String password) throws IOException {
        Extraction row = repository.findById(sourcePath);
        if (row == null) {
            throw new NoSuchElementException("No extraction found for path: " + sourcePath);
        }
        if (row.status != ExtractionStatus.FAILED || row.error == null || !row.error.contains("InvalidPasswordException")) {
            throw new IllegalStateException("This file is not waiting for a password");
        }
        Path file = Path.of(row.sourcePath);
        if (!Files.isRegularFile(file)) {
            throw new NoSuchFileException(file.toString());
        }
        ExtractionRules.Kind kind = ExtractionRules.kindOf(file);
        if (kind != ExtractionRules.Kind.PDF) {
            throw new IllegalStateException("Only PDF files can be unlocked");
        }
        Run run = new Run(createLocator(Paths.get(filesystemPathToWatch).toAbsolutePath().normalize()));
        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
        Candidate candidate = new Candidate(file, attrs.lastModifiedTime().toMillis(), attrs.size());
        String hash = Hashing.sha256(file);
        run.lock.lock();
        try {
            extractAndWrite(row, candidate, kind, hash, run, password);
        } finally {
            run.lock.unlock();
        }
    }

    private void extractAndWrite(Extraction row, Candidate c, ExtractionRules.Kind kind, String hash, Run run,
                                 String oneTimePassword) throws IOException {
        Path file = c.path();
        Path output = run.locator.outputFor(file);
        OutputWriter.Inspection inspection = writer.inspect(output, row != null ? row.writtenSha256 : null);

        Extraction target = row != null ? row : new Extraction();
        boolean sourceUnchanged = row != null && hash.equals(row.contentSha256);
        target.sourcePath = file.toString();
        target.relativePath = run.locator.relativeSource(file);
        target.outputPath = output.toString();
        target.sourceLastModified = c.lastModified();

        switch (inspection.state()) {
            case FOREIGN -> throw new IOException(
                    "Output path is occupied by a file without Quanta front matter: " + output);
            case EDITED -> {
                target.text = inspection.parsed().body();
                if (sourceUnchanged) {
                    target.status = ExtractionStatus.DONE;
                    target.error = null;
                    repository.save(target);
                    run.unchanged++;
                } else {
                    target.contentSha256 = hash;
                    target.status = ExtractionStatus.CONFLICT;
                    target.error = "Source changed, but the output was edited manually and was left untouched";
                    LOG.warnf("CONFLICT: %s changed, but %s was edited manually; keeping the manual edit",
                            file, output);
                    repository.save(target);
                    run.conflicts++;
                }
                return;
            }
            case UNTRACKED -> {
                FrontMatter existing = inspection.parsed().frontMatter();
                if (hash.equals(existing.sourceSha256())) {
                    // Output of a previous run whose database row got lost: adopt it instead of re-extracting.
                    target.contentSha256 = hash;
                    target.status = ExtractionStatus.DONE;
                    target.error = null;
                    target.method = existing.method();
                    target.model = existing.model();
                    target.extractedAt = existing.extractedAt() != null ? existing.extractedAt() : Instant.now();
                    target.writtenSha256 = inspection.sha256();
                    target.text = inspection.parsed().body();
                    repository.save(target);
                    run.unchanged++;
                    return;
                }
            }
            default -> {
            }
        }

        // The slow part (OCR / vision calls) runs without the run lock so other files can be extracted meanwhile.
        ExtractedDocument document;
        run.lock.unlock();
        try {
            document = oneTimePassword == null ? extractor.extract(file, kind)
                    : extractor.extract(file, kind, oneTimePassword);
        } finally {
            run.lock.lock();
        }
        if (document.method() == ExtractionMethod.VISION || document.method() == ExtractionMethod.MIXED
                || document.method() == ExtractionMethod.IMAGE_DESCRIPTION) {
            run.visionSucceeded = true;
            run.consecutiveVisionUnavailable = 0;
            run.consecutiveVisionFailures = 0;
        }
        FrontMatter frontMatter = new FrontMatter(run.locator.relativeSource(file), hash,
                document.method().label(), document.model(), Instant.now());
        String body = document.body();
        target.writtenSha256 = writer.write(output, frontMatter, body);
        target.contentSha256 = hash;
        target.method = document.method().label();
        target.model = document.model();
        target.status = ExtractionStatus.DONE;
        target.error = null;
        target.pageCount = document.pages().size();
        target.extractedAt = frontMatter.extractedAt();
        target.text = body;
        repository.save(target);
        run.extracted++;
        LOG.infof("Extracted %s (%s, %d page(s))", file, target.method, target.pageCount);
    }

    private void markWithoutExtraction(Extraction row, Candidate c, OutputLocator locator, ExtractionStatus status,
                                       String error) {
        if (row != null && row.status == status && Objects.equals(row.sourceLastModified, c.lastModified())) {
            return;
        }
        Extraction target = row != null ? row : new Extraction();
        target.sourcePath = c.path().toString();
        target.relativePath = locator.relativeSource(c.path());
        target.status = status;
        target.error = error;
        target.sourceLastModified = c.lastModified();
        repository.save(target);
    }

    private void recordFailure(Candidate c, OutputLocator locator, Exception e) {
        try {
            Extraction target = Optional.ofNullable(repository.findById(c.path().toString())).orElseGet(Extraction::new);
            target.sourcePath = c.path().toString();
            target.relativePath = locator.relativeSource(c.path());
            target.status = ExtractionStatus.FAILED;
            target.error = e.toString();
            target.extractedAt = Instant.now();
            target.sourceLastModified = c.lastModified();
            repository.save(target);
        } catch (RuntimeException persistError) {
            LOG.errorf(persistError, "Could not record failure for %s", c.path());
        }
    }

    // ---------------------------------------------------------------- sync

    /** Minimum number of vanished sources before the ratio check can trip the guard. */
    static final int MIN_VANISHED_FOR_GUARD = 10;

    /**
     * Decides whether the deletion guard trips: too many tracked sources vanished at once, or the walk found
     * nothing at all while rows exist (e.g. empty bind mount, unmounted NAS).
     */
    static boolean shouldSkipDeletions(int tracked, int vanished, int candidates, double maxDeletionRatio) {
        if (tracked <= 0) {
            return false;
        }
        if (candidates == 0) {
            return true;
        }
        return vanished > MIN_VANISHED_FOR_GUARD && (double) vanished / tracked > maxDeletionRatio;
    }

    /** Returns true if the deletion guard tripped and all deletions were skipped. */
    private boolean sync(Run run, List<Candidate> candidates) throws IOException {
        List<ExtractionRef> refs = repository.listRefs();
        // The emptiest folder that should hold files counts, so that a full inbox cannot hide an unmounted folder.
        int candidateCount = run.locator.sourceRoots().stream()
                .filter(root -> refs.stream().anyMatch(ref -> Path.of(ref.sourcePath()).startsWith(root)))
                .mapToInt(root -> (int) candidates.stream().filter(c -> c.path().startsWith(root)).count())
                .min().orElse(candidates.size());
        int vanished = 0;
        for (ExtractionRef ref : refs) {
            if (!Files.exists(Path.of(ref.sourcePath()))) {
                vanished++;
            }
        }
        if (shouldSkipDeletions(refs.size(), vanished, candidateCount, config.maxDeletionRatio())) {
            LOG.errorf("DELETIONS SKIPPED: %d of %d tracked sources are missing (%d candidate files found under %s). "
                    + "This looks like a wrong or unmounted watched folder, so nothing was deleted (no rows, "
                    + "outputs, orphan outputs or empty directories). If the files were really removed, "
                    + "temporarily set quanta.extraction.max-deletion-ratio=1.0 (and make sure the folder "
                    + "contains at least one file), run again, then restore the setting.",
                    vanished, refs.size(), candidateCount, run.locator.root());
            return true;
        }
        for (ExtractionRef ref : refs) {
            if (Files.exists(Path.of(ref.sourcePath()))) {
                continue;
            }
            LOG.infof("Source vanished: %s", ref.sourcePath());
            if (ref.outputPath() != null) {
                writer.deleteIfOurs(Path.of(ref.outputPath()));
            }
            repository.remove(ref.sourcePath());
            run.deleted++;
        }

        List<Path> outputs = new ArrayList<>();
        for (Path base : run.locator.outputBases()) {
            if (Files.isDirectory(base)) {
                try (Stream<Path> walk = Files.walk(base)) {
                    walk.filter(Files::isRegularFile).filter(ExtractionRules::isOutputFile).forEach(outputs::add);
                }
            }
        }
        for (Path output : outputs) {
            if (!Files.exists(run.locator.sourceFor(output)) && writer.deleteIfOurs(output)) {
                LOG.infof("Removed orphan output %s", output);
                run.orphans++;
            }
        }
        if (run.locator.mirrorRoot() != null && Files.isDirectory(run.locator.mirrorRoot())) {
            removeEmptyDirectories(run.locator.mirrorRoot());
        }
        return false;
    }

    private void removeEmptyDirectories(Path mirrorRoot) throws IOException {
        Files.walkFileTree(mirrorRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (!dir.equals(mirrorRoot)) {
                    try (Stream<Path> children = Files.list(dir)) {
                        if (children.findAny().isEmpty()) {
                            Files.delete(dir);
                        }
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
