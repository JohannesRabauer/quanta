package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static dev.rabauer.quanta.backend.storage.FileMetadata.toAbsoluteFileString;

@ApplicationScoped
public class FileWatcherService {

    private static final Logger LOG = Logger.getLogger(FileWatcherService.class);
    @Inject
    FileMetadataRepository fileMetadataRepository;

    @Inject
    EmbeddingService embeddingService;

    @Inject
    TextExtractorService textExtractorService;

    @Inject
    SummarizerService summarizerService;

    @Inject
    TagAndRelationService tagAndRelationService;

    @ConfigProperty(name = "quanta.filesystem.path")
    private String filesystemPathToWatch;

    @Scheduled(every = "600s")
    void checkFiles() {
        Path root = Paths.get(filesystemPathToWatch);

        LOG.infof("Starting file scan in path: %s", root);

        Set<String> existingPaths = new HashSet<>();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile).forEach(path -> {
                existingPaths.add(toAbsoluteFileString(path));
                processFile(path);
            });
        } catch (IOException e) {
            LOG.error("Error while scanning files", e);
            return;
        }

        purgeDeletedFiles(existingPaths);
    }

    /**
     * Detects {@link FileMetadata} rows whose backing file no longer exists on disk
     * (i.e. it was deleted since the last scan) and removes their metadata and embedding.
     */
    void purgeDeletedFiles(Set<String> existingPaths) {
        for (FileMetadata metadata : fileMetadataRepository.listAll()) {
            String path = metadata.getPath();
            if (!existingPaths.contains(path) && !Files.exists(Path.of(path))) {
                removeDeletedFile(metadata);
            }
        }
    }

    /**
     * Purges the metadata row and embedding for a file that has been deleted from disk.
     */
    @Transactional
    public void removeDeletedFile(FileMetadata metadata) {
        LOG.infof("File deleted: %s — purging metadata and embedding", metadata.getPath());
        if (metadata.getVectorUUID() != null) {
            embeddingService.removeEmbeddings(List.of(metadata.getVectorUUID()));
        }
        fileMetadataRepository.deleteById(metadata.getPath());
    }

    public void processFile(Path filePath) {
        try {
            long lastModified = Files.getLastModifiedTime(filePath).toMillis();
            FileMetadata existingMetadata = ensureMetadata(lastModified, filePath);

            if (existingMetadata.getLastModified() == null || existingMetadata.getLastModified() != lastModified) {
                // file changed
                onFileChanged(existingMetadata.getVectorUUID(), filePath, lastModified);
            } else {
                LOG.debugf("File unchanged: %s (lastModified=%d)", filePath, lastModified);
            }
        } catch (Exception e) {
            LOG.errorf(e, "Failed to process file: %s", filePath);
        }
    }

    @Transactional
    public FileMetadata ensureMetadata(long lastModified, Path filePath) {
        FileMetadata existingMetadata = fileMetadataRepository.findById(toAbsoluteFileString(filePath));

        if (existingMetadata == null || existingMetadata.getLastModified() == null) {
            // new file, store timestamp — use absolute path so later lookups/updates match
            return fileMetadataRepository.saveMetadata(toAbsoluteFileString(filePath), null, null, null, null);
        }
        return existingMetadata;
    }

    /**
     * Called whenever a file has changed or is new.
     */
    private void onFileChanged(String uuid, Path filePath, long lastModified) {
        LOG.infof("File changed: %s (lastModified=%d)", filePath, lastModified);
        String fileSummary = null;
        String tags = null;
        String relations = null;
        String content = textExtractorService.extractFromFile(filePath);
        if (content != null && !content.isBlank()) {
            fileSummary = summarizerService.summarize(content);
            String analysis = tagAndRelationService.analyze(content);
            if (analysis != null) {
                tags = extractFromAnalysis(analysis, "Tags:");
                relations = extractFromAnalysis(analysis, "Relations:");
            }
            embeddingService.embedFileWithContent(uuid, filePath, content, fileSummary);
        }
        updateMetadata(filePath, lastModified, fileSummary, tags, relations);
    }

    private String extractFromAnalysis(String analysis, String prefix) {
        for (String line : analysis.split("\n")) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    @Transactional
    public void updateMetadata(Path filePath, long lastModified, String fileSummary, String tags, String relations) {
        fileMetadataRepository.updateMetadata(toAbsoluteFileString(filePath), lastModified, fileSummary, tags, relations);
    }
}
