package dev.rabauer.quanta.backend.storage;

/**
 * Summary, tags and relations of an indexed file (table {@code file_metadata}). A plain, detached value holder;
 * persistence is done by {@link FileMetadataRepository} (jOOQ).
 */
public class FileMetadata {

    private String path;
    private Long lastModified;
    private String contentSha256;

    /** SHA-256 of the extraction text this row was indexed from (null for rows indexed by older versions). */
    private String indexedTextSha256;

    /** Version of the indexing recipe (prompts, chunking) the row was produced with; see IndexingService. */
    private Integer indexVersion;

    private String summary;
    private String tags;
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
