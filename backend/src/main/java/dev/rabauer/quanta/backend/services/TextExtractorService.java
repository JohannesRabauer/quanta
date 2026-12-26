package dev.rabauer.quanta.backend.services;

import jakarta.enterprise.context.ApplicationScoped;
import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.sax.BodyContentHandler;
import org.xml.sax.SAXException;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

@ApplicationScoped
public class TextExtractorService {

    public String extractFromFile(Path filePath) {
        AutoDetectParser parser = new AutoDetectParser();
        BodyContentHandler handler = new BodyContentHandler(-1);
        Metadata metadata = new Metadata();
        try (InputStream stream = new FileInputStream(filePath.toFile())) {
            parser.parse(stream, handler, metadata);
            return mailHeader(metadata) + handler.toString();
        } catch (IOException | SAXException | TikaException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Sender, recipients, date (UTC) and subject of an e-mail (.eml, .msg) as "Name: value" lines. Tika reports them
     * only as metadata, so without this they would be missing from the extracted text. Empty for all other files.
     */
    private static String mailHeader(Metadata metadata) {
        if (metadata.get(Message.MESSAGE_FROM) == null) {
            return "";
        }
        StringBuilder header = new StringBuilder();
        appendLine(header, "From", metadata.getValues(Message.MESSAGE_FROM));
        appendLine(header, "To", metadata.getValues(Message.MESSAGE_TO));
        appendLine(header, "Cc", metadata.getValues(Message.MESSAGE_CC));
        appendLine(header, "Date", metadata.getValues(TikaCoreProperties.CREATED));
        appendLine(header, "Subject", metadata.getValues(TikaCoreProperties.TITLE));
        return header.append('\n').toString();
    }

    private static void appendLine(StringBuilder out, String name, String[] values) {
        if (values.length > 0) {
            out.append(name).append(": ").append(String.join(", ", values)).append('\n');
        }
    }
}
