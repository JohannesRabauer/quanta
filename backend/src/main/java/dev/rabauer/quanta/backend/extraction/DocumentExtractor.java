package dev.rabauer.quanta.backend.extraction;

import dev.rabauer.quanta.backend.services.TextExtractorService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Dispatches a source file to the right extraction technique. */
@ApplicationScoped
public class DocumentExtractor {

    @Inject
    VisionOcrService vision;

    @Inject
    PdfExtractor pdfExtractor;

    @Inject
    TextExtractorService textExtractor;

    @Inject
    ArchiveLister archiveLister;

    @Inject
    ExtractionConfig config;

    public ExtractedDocument extract(Path file, ExtractionRules.Kind kind) throws IOException {
        return switch (kind) {
            case IMAGE -> extractImageOrMislabelledPdf(file);
            case PDF -> pdfExtractor.extract(file);
            case TIKA -> new ExtractedDocument(List.of(textExtractor.extractFromFile(file)), ExtractionMethod.TIKA, null);
            case ARCHIVE -> archiveLister.list(file);
            case UNSUPPORTED -> throw new IllegalArgumentException("Unsupported file type: " + file.getFileName());
        };
    }

    /**
     * Files named *.jpg that are really PDFs exist (downloads saved under a wrong extension): if no image reader
     * understands the file but its first bytes say PDF, it is extracted as a PDF. (Checked only on failure so that
     * unchanged files are never read just to look at their header.)
     */
    private ExtractedDocument extractImageOrMislabelledPdf(Path file) throws IOException {
        try {
            return extractImage(file);
        } catch (IOException e) {
            if (ExtractionRules.sniff(file) == ExtractionRules.Kind.PDF) {
                return pdfExtractor.extract(file);
            }
            throw e;
        }
    }

    /** Like {@link #extract(Path, ExtractionRules.Kind)}, but opens a PDF with a one-time password. */
    public ExtractedDocument extract(Path file, ExtractionRules.Kind kind, String pdfPassword) throws IOException {
        if (kind != ExtractionRules.Kind.PDF) {
            throw new IllegalArgumentException("A password only applies to PDF files");
        }
        return pdfExtractor.extract(file, pdfPassword);
    }

    private ExtractedDocument extractImage(Path file) throws IOException {
        List<VisionResult> results = ImageSupport.mapPages(file, image -> {
            try {
                return vision.recognize(ImageSupport.downscale(image, config.maxImageEdge()));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        boolean allDescriptions = results.stream().allMatch(VisionResult::noText);
        ExtractionMethod method = allDescriptions ? ExtractionMethod.IMAGE_DESCRIPTION : ExtractionMethod.VISION;
        return new ExtractedDocument(results.stream().map(VisionResult::text).toList(), method, vision.modelName());
    }
}
