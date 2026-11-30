package dev.rabauer.quanta.backend.storage;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "file_metadata")
public class FileMetadata extends PanacheEntityBase {

    @Id
    @Column(name = "path", nullable = false, unique = true, length = 1024)
    private String path;

    @Column(name = "last_modified")
    private Long lastModified;

    @Column(name = "content_sha256", length = 64)
    private String contentSha256;

    /** SHA-256 of the extraction text this row was indexed from (null for rows indexed by older versions). */
    @Column(name = "indexed_text_sha256", length = 64)
    private String indexedTextSha256;

    /** Version of the indexing recipe (prompts, chunking) the row was produced with; see IndexingService. */
    @Column(name = "index_version")
    private Integer indexVersion;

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

    public Integer getIndexVersion() {
        return indexVersion;
    }

    public void setIndexVersion(Integer indexVersion) {
        this.indexVersion = indexVersion;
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
