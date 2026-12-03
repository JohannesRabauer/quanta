package dev.rabauer.quanta.backend.extraction;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Per page: use the text layer if it is usable, otherwise render the page and ask the vision model. */
@ApplicationScoped
public class PdfExtractor {

    @Inject
    VisionOcrService vision;

    @Inject
    ExtractionConfig config;

    public ExtractedDocument extract(Path pdf) throws IOException {
        return extract(pdf, null);
    }

    /**
     * @param password one-time password typed by the user for this file (null = use the configured passwords);
     *                 it is only used to open the document and is not kept anywhere
     */
    public ExtractedDocument extract(Path pdf, String password) throws IOException {
        List<String> pages = new ArrayList<>();
        boolean usedText = false;
        boolean usedVision = false;
        boolean allDescriptions = true;

        try (PDDocument document = password != null ? Loader.loadPDF(pdf.toFile(), password) : open(pdf)) {
            PDFRenderer renderer = new PDFRenderer(document);
            PDFTextStripper stripper = new PDFTextStripper();
            int pageCount = document.getNumberOfPages();
            for (int page = 1; page <= pageCount; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String layerText = stripper.getText(document);
                if (hasUsableTextLayer(layerText, config.pdfMinTextChars())) {
                    pages.add(layerText.strip());
                    usedText = true;
                    continue;
                }
                BufferedImage rendered = renderer.renderImageWithDPI(page - 1, config.pdfRenderDpi(), ImageType.RGB);
                VisionResult result = vision.recognize(ImageSupport.downscale(rendered, config.maxImageEdge()));
                pages.add(result.text());
                usedVision = true;
                allDescriptions &= result.noText();
            }
        }

        ExtractionMethod method;
        if (usedText && usedVision) {
            method = ExtractionMethod.MIXED;
        } else if (usedVision) {
            method = allDescriptions ? ExtractionMethod.IMAGE_DESCRIPTION : ExtractionMethod.VISION;
        } else {
            method = ExtractionMethod.PDF_TEXT;
        }
        return new ExtractedDocument(pages, method, usedVision ? vision.modelName() : null);
    }

    /**
     * Opens the PDF with the empty password first (most "encrypted" PDFs only restrict printing/copying), then
     * with each configured password in turn. The passwords are never logged or stored.
     */
    PDDocument open(Path pdf) throws IOException {
        try {
            return Loader.loadPDF(pdf.toFile());
        } catch (InvalidPasswordException first) {
            for (String password : config.pdfPasswords().orElse(List.of())) {
                try {
                    return Loader.loadPDF(pdf.toFile(), password);
                } catch (InvalidPasswordException wrong) {
                    // try the next one
                }
            }
            throw first;
        }
    }

    /** A text layer counts if it has at least {@code minChars} letters or digits. */
    static boolean hasUsableTextLayer(String text, int minChars) {
        if (text == null) {
            return false;
        }
        int meaningful = 0;
        for (int i = 0; i < text.length() && meaningful < minChars; ) {
            int cp = text.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) {
                meaningful++;
            }
            i += Character.charCount(cp);
        }
        return meaningful >= minChars;
    }
}
