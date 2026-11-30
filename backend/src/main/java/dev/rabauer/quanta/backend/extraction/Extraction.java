package dev.rabauer.quanta.backend.extraction;

import java.time.Instant;

/**
 * One row per source file: the result of the extraction stage (table {@code extraction}). A plain, detached
 * value holder; persistence is done by {@link ExtractionRepository} (jOOQ).
 */
public class Extraction {

    public String sourcePath;
    public String relativePath;
    public String contentSha256;
    public String outputPath;
    public String method;
    public String model;
    public ExtractionStatus status;
    public String error;
    public Integer pageCount;
    public Instant extractedAt;
    public String writtenSha256;
    public String text;

    /** SHA-256 of {@link #text}; maintained by {@link ExtractionRepository#save}. Null for rows from older versions. */
    public String textSha256;

    public Long sourceLastModified;
}
