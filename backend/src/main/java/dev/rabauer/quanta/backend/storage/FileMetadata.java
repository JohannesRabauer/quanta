package dev.rabauer.quanta.backend.storage;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.nio.file.Path;
import java.util.UUID;

@Entity
@Table(name = "file_metadata")
public class FileMetadata extends PanacheEntityBase {

    @Id
    @Column(name = "path", nullable = false, unique = true, length = 1024)
    private String path;

    @Column(name = "last_modified")
    private Long lastModified;

    @Column(name = "vector_uuid")
    private String vectorUUID;

    @Column(name = "content_sha256", length = 64)
    private String contentSha256;

    /** SHA-256 of the extraction text this row was indexed from (null for rows indexed by older versions). */
    @Column(name = "indexed_text_sha256", length = 64)
    private String indexedTextSha256;

    @Column(name = "summary", columnDefinition = "TEXT")
    private String summary;

    @Column(name = "tags", columnDefinition = "TEXT")
    private String tags;

    @Column(name = "relations", columnDefinition = "TEXT")
    private String relations;

    public FileMetadata() {
    }

    public FileMetadata(String path, Long lastModified, String summary, String tags, String relations) {
        this.path = path;
        this.lastModified = lastModified;
        this.summary = summary;
        this.tags = tags;
        this.relations = relations;
        this.vectorUUID = UUID.randomUUID().toString();
    }

    public static String toAbsoluteFileString(Path filePath) {
        return filePath.toAbsolutePath().toString();
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public Long getLastModified() {
        return lastModified;
    }

    public void setLastModified(Long lastModified) {
        this.lastModified = lastModified;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public String getVectorUUID() {
        return vectorUUID;
    }

    public void setVectorUUID(String vectorUUID) {
        this.vectorUUID = vectorUUID;
    }

    public String getContentSha256() {
        return contentSha256;
    }

    public void setContentSha256(String contentSha256) {
        this.contentSha256 = contentSha256;
    }

    public String getIndexedTextSha256() {
        return indexedTextSha256;
    }

    public void setIndexedTextSha256(String indexedTextSha256) {
        this.indexedTextSha256 = indexedTextSha256;
    }

    public String getTags() {
        return tags;
    }

    public void setTags(String tags) {
        this.tags = tags;
    }

    public String getRelations() {
        return relations;
    }

    public void setRelations(String relations) {
        this.relations = relations;
    }
}
