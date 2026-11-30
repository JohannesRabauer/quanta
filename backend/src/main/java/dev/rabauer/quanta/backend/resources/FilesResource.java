package dev.rabauer.quanta.backend.resources;

import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.services.RetrievalService;
import dev.rabauer.quanta.backend.services.SearchFilters;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.nio.file.Files;
import java.util.List;

@Path("/")
public class FilesResource {

    @Inject
    RetrievalService retrievalService;

    @Inject
    FileMetadataRepository fileMetadataRepository;

    @Inject
    ExtractionRepository extractionRepository;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/searchFiles")
    public List<FileMetadataDto> searchFiles(
            @QueryParam("prompt") String prompt,
            @QueryParam("extension") String extension,
            @QueryParam("modifiedAfter") Long modifiedAfter,
            @QueryParam("modifiedBefore") Long modifiedBefore,
            @QueryParam("tag") String tag,
            @QueryParam("topK") Integer topK) {
        SearchFilters filters = filters(extension, modifiedAfter, modifiedBefore, tag);
        return retrievalService.findFiles(requireNonBlank(prompt, "prompt"), filters, topK);
    }

    /** Exact full-text search over the extracted document text; takes the same filters as {@code /searchFiles}. */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/searchFullText")
    public List<FileMetadataDto> searchFullText(
            @QueryParam("q") String q,
            @QueryParam("extension") String extension,
            @QueryParam("modifiedAfter") Long modifiedAfter,
            @QueryParam("modifiedBefore") Long modifiedBefore,
            @QueryParam("tag") String tag) {
        return retrievalService.findFilesFullText(requireNonBlank(q, "q"),
                filters(extension, modifiedAfter, modifiedBefore, tag));
    }

    private SearchFilters filters(String extension, Long modifiedAfter, Long modifiedBefore, String tag) {
        return new SearchFilters(
                blankToNull(extension) != null ? stripLeadingDot(extension) : null,
                modifiedAfter,
                modifiedBefore,
                blankToNull(tag)
        );
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/searchByTag")
    public List<FileMetadataDto> searchByTag(@QueryParam("tag") String tag) {
        return retrievalService.findFilesByTag(requireNonBlank(tag, "tag"));
    }

    /** All tags with the number of files carrying them, most used first. */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/tags")
    public List<TagCount> tags() {
        return fileMetadataRepository.tagCounts();
    }

    /** Metadata of one known file (also files that are extracted but not indexed yet). */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/files/metadata")
    public FileMetadataDto metadata(@QueryParam("path") String path) {
        String normalizedPath = requireNonBlank(path, "path");
        return retrievalService.findFile(normalizedPath)
                .orElseThrow(() -> new NotFoundException("No file found for path: " + normalizedPath));
    }

    /**
     * Serves an original document so the browser can show it. Only paths Quanta tracks (extraction or metadata
     * rows) are served, never arbitrary files.
     */
    @GET
    @Path("/files/original")
    public Response original(@QueryParam("path") String path) {
        String normalizedPath = requireNonBlank(path, "path");
        boolean known = extractionRepository.findById(normalizedPath) != null
                || fileMetadataRepository.findById(normalizedPath) != null;
        java.nio.file.Path file;
        try {
            file = java.nio.file.Path.of(normalizedPath);
        } catch (java.nio.file.InvalidPathException e) {
            throw new NotFoundException("No file found for path: " + normalizedPath);
        }
        if (!known || !Files.isRegularFile(file)) {
            throw new NotFoundException("No file found for path: " + normalizedPath);
        }
        return OriginalFileResponse.of(file);
    }

    @POST
    @Path("/updateTags")
    @Transactional
    public void updateTags(@QueryParam("path") String path, String tags) {
        String normalizedPath = requireNonBlank(path, "path");
        boolean updated = fileMetadataRepository.updateTags(normalizedPath, tags);
        if (!updated) {
            throw new NotFoundException("No file metadata found for path: " + normalizedPath);
        }
    }

    private String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(fieldName + " must not be blank");
        }
        return value.trim();
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private String stripLeadingDot(String extension) {
        String trimmed = extension.trim();
        return trimmed.startsWith(".") ? trimmed.substring(1) : trimmed;
    }
}
