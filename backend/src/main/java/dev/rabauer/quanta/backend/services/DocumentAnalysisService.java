package dev.rabauer.quanta.backend.services;

import dev.langchain4j.model.output.structured.Description;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.RegisterAiService;

import java.util.List;

/** One LLM call that produces summary, tags and relations of a document as structured output. */
// No chat memory: every document is analysed on its own. (With the default memory, the request-scoped service of a
// long indexing run would carry the previous documents into every prompt and overflow the context.)
@RegisterAiService(modelName = "indexing", chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
public interface DocumentAnalysisService {

    /** Raw model output; cleaned up by {@link IndexingService}. */
    record DocumentAnalysis(
            @Description("Summary of the document in at most 300 characters, plain text without any formatting, "
                    + "written in the language of the document")
            String summary,
            @Description("5 to 12 lower-case keywords or short keyphrases, from specific to general, "
                    + "in the language of the document; only topics that really occur in the document")
            List<String> tags,
            @Description("3 to 5 broader topics or kinds of documents this document is related to, never empty")
            List<String> relations) {
    }

    @SystemMessage("""
            You analyze documents for a personal search index. Answer only with the requested structured data.
            Use only information that is present in the document; never invent names, numbers or topics.
            Write the summary and the tags in the same language as the document.
            The summary is plain text (no Markdown, no lists, no headings) and at most 300 characters.
            The relations list must always contain 3 to 5 broader topics this document relates to, never an empty list.
            """)
    @UserMessage("Document:\n\n{content}\n\nNow return the summary, the tags and 3 to 5 relations (never an empty list).")
    DocumentAnalysis analyze(@V("content") String content);
}
