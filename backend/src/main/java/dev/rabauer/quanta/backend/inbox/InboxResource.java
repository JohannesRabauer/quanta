package dev.rabauer.quanta.backend.inbox;

import dev.rabauer.quanta.backend.extraction.ExtractionRules;
import dev.rabauer.quanta.backend.extraction.ExtractionService;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;

/** Adding letters in the browser, and importing mail. */
@Path("/inbox")
@Produces(MediaType.APPLICATION_JSON)
public class InboxResource {

    /** Keep in step with quarkus.http.limits.max-body-size. */
    private static final long MAX_UPLOAD_BYTES = 50L * 1024 * 1024;

    @Inject
    Inbox inbox;

    @Inject
    MailImportService mail;

    @Inject
    ExtractionService extraction;

    public record StatusView(boolean uploads, MailImportService.Status mail) {
    }

    public record Saved(String path) {
    }

    @GET
    @Path("/status")
    public StatusView status() {
        return new StatusView(inbox.root().isPresent(), mail.status());
    }

    /**
     * Saves one file; it is read with the next scan. PUT with a binary body on purpose: unlike a form post, another
     * website cannot make the browser send it.
     */
    @PUT
    @Path("/files")
    @Consumes(MediaType.APPLICATION_OCTET_STREAM)
    public Response upload(@QueryParam("name") String name, InputStream content) throws IOException {
        if (inbox.root().isEmpty()) {
            return problem(Response.Status.CONFLICT, "Adding files is not set up: quanta.inbox.path is missing");
        }
        String safe = fileName(name);
        java.nio.file.Path file = java.nio.file.Path.of(safe);
        if (ExtractionRules.extension(file).isEmpty() || ExtractionRules.kindOf(file) == ExtractionRules.Kind.UNSUPPORTED
                || ExtractionRules.isIgnoredFile(file)) {
            return problem(Response.Status.UNSUPPORTED_MEDIA_TYPE, "Quanta cannot read this kind of file: " + safe);
        }
        try {
            return Response.status(Response.Status.CREATED)
                    .entity(new Saved(inbox.saveAsNew("added", LocalDate.now() + " " + safe, content, MAX_UPLOAD_BYTES).toString())).build();
        } catch (Inbox.FileTooLargeException e) {
            return problem(Response.Status.REQUEST_ENTITY_TOO_LARGE, "Files can have at most 50 MB");
        }
    }

    /** Fetches new mail and reads it, in the background (202); 409 if no mailbox is set up or it is being read. */
    @POST
    @Path("/mail")
    @Consumes(MediaType.WILDCARD)
    public Response fetchMail() {
        if (!mail.isConfigured() || mail.status().running()) {
            return problem(Response.Status.CONFLICT, mail.isConfigured() ? "Mail is already being fetched" : "No mailbox is set up");
        }
        Thread.ofPlatform().name("quanta-mail").daemon().start(() -> {
            if (mail.run().filter(r -> r.saved() > 0).isPresent()) {
                extraction.startAsync();
            }
        });
        return Response.accepted().build();
    }

    /** Keeps the extension even if the name has to be shortened. */
    private static String fileName(String name) {
        if (name == null || name.isBlank()) {
            throw new BadRequestException("name must not be blank");
        }
        int dot = name.lastIndexOf('.');
        return dot < 0 ? Inbox.safeName(name, "file")
                : Inbox.safeName(name.substring(0, dot), "file") + "." + Inbox.safeName(name.substring(dot + 1), "");
    }

    private static Response problem(Response.Status status, String message) {
        return Response.status(status).entity(message).type(MediaType.TEXT_PLAIN_TYPE.withCharset("UTF-8")).build();
    }
}
