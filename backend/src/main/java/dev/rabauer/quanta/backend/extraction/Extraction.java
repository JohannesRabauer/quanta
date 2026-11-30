package dev.rabauer.quanta.backend.extraction;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** One row per source file: the result of the extraction stage. */
@Entity
@Table(name = "extraction")
public class Extraction extends PanacheEntityBase {

    @Id
    @Column(name = "source_path", nullable = false, length = 2048)
    public String sourcePath;

    @Column(name = "relative_path", length = 2048)
    public String relativePath;

    @Column(name = "content_sha256", length = 64)
    public String contentSha256;

    @Column(name = "output_path", length = 2048)
    public String outputPath;

    @Column(name = "method", length = 32)
    public String method;

    @Column(name = "model", length = 128)
    public String model;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    public ExtractionStatus status;

    @Column(name = "error", columnDefinition = "TEXT")
    public String error;

    @Column(name = "page_count")
    public Integer pageCount;

    @Column(name = "extracted_at")
    public Instant extractedAt;

    @Column(name = "written_sha256", length = 64)
    public String writtenSha256;

    @Column(name = "text", columnDefinition = "TEXT")
    public String text;

    /** SHA-256 of {@link #text}; maintained by {@link ExtractionRepository#save}. Null for rows from older versions. */
    @Column(name = "text_sha256", length = 64)
    public String textSha256;

    @Column(name = "source_last_modified")
    public Long sourceLastModified;
}
