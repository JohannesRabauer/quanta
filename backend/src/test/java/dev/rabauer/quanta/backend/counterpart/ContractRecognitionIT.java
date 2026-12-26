package dev.rabauer.quanta.backend.counterpart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rabauer.quanta.backend.PostgresTestResource;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Not a test of the build: measures with the real model how well contracts are read, against experiments/contracts.
 * Runs only if QUANTA_MEASURE_OLLAMA names an Ollama server. QUANTA_MEASURE_SET picks another folder.
 */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource.class)
@TestProfile(ContractRecognitionIT.RealModel.class)
@EnabledIfEnvironmentVariable(named = "QUANTA_MEASURE_OLLAMA", matches = "http.*")
class ContractRecognitionIT {

    public static class RealModel implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            String url = System.getenv("QUANTA_MEASURE_OLLAMA");
            return url == null ? Map.of() : Map.of("quarkus.langchain4j.ollama.base-url", url, "quarkus.langchain4j.ollama.counterpart.base-url", url);
        }
    }

    @Inject
    ContractFinder finder;

    @Test
    void measure() throws Exception {
        Path set = Path.of("../experiments", Optional.ofNullable(System.getenv("QUANTA_MEASURE_SET")).orElse("contracts"));
        int falseAlarms = 0;
        int missed = 0;
        int fields = 0;
        int wrong = 0;
        int empty = 0;
        List<String> report = new ArrayList<>();
        for (JsonNode gold : new ObjectMapper().readTree(set.resolve("gold.json").toFile()).get("documents")) {
            String file = gold.get("file").asText();
            Optional<ContractFinder.Found> found = finder.find(text(set.resolve("documents").resolve(file)), LocalDate.of(2026, 12, 26), "Mara Vogt", 9000);
            boolean contract = gold.get("contract").asBoolean();
            if (contract != found.isPresent()) {
                report.add(file + (contract ? ": MISSED" : ": FALSE ALARM " + found.get()));
                missed += contract ? 1 : 0;
                falseAlarms += contract ? 0 : 1;
            }
            if (!contract || found.isEmpty()) {
                continue;
            }
            ContractFinder.Found f = found.get();
            ContractTerms t = f.terms();
            Object[][] pairs = {
                    {"startsOn", date(gold, "startsOn"), t.startsOn()}, {"endsOn", date(gold, "endsOn"), t.endsOn()},
                    {"term", period(gold, "term"), t.term()}, {"notice", period(gold, "notice"), Period.ZERO.equals(t.notice()) ? null : t.notice()}, {"renewal", period(gold, "renewal"), t.renewal()},
                    {"after", value(gold, "after"), t.continuation().name()},
                    {"cancelTo", value(gold, "cancelTo"), t.cancelTo() == ContractTerms.CancelTo.ANY_DAY ? null : t.cancelTo().name()},
                    {"price", gold.get("amount").isNull() ? null : gold.get("amount").asDouble() + value(gold, "every"),
                            f.price() == null ? null : f.price().amount().doubleValue() + f.every().name()}};
            for (Object[] p : pairs) {
                fields++;
                if (!Objects.equals(p[1], p[2])) {
                    wrong += p[2] == null ? 0 : 1;
                    empty += p[2] == null ? 1 : 0;
                    report.add(file + ": " + p[0] + " expected " + p[1] + ", got " + p[2]);
                }
            }
        }
        report.add("missed " + missed + ", false alarms " + falseAlarms + ", fields " + fields + ", wrong " + wrong + ", left empty " + empty);
        Files.write(Path.of("target", "contract-recognition.txt"), report);
        assertTrue(fields > 0, "nothing was recognised");
    }

    private static String text(Path file) throws Exception {
        if (!file.toString().endsWith(".eml")) {
            return Files.readString(file);
        }
        try (var in = Files.newInputStream(file)) {
            MimeMessage m = new MimeMessage(null, in);
            return "From: " + m.getFrom()[0] + "\nSubject: " + m.getSubject() + "\n\n" + body(m);
        }
    }

    private static String body(MimeMessage m) throws Exception {
        return m.getContent() instanceof String s ? s : throwUnreadable();
    }

    private static String throwUnreadable() throws IOException {
        throw new IOException("only plain text mails");
    }

    private static String value(JsonNode n, String name) {
        return n.get(name).isNull() ? null : n.get(name).asText();
    }

    private static LocalDate date(JsonNode n, String name) {
        return value(n, name) == null ? null : LocalDate.parse(value(n, name));
    }

    /** Years count as twelve months, as in {@link Durations}. */
    private static Period period(JsonNode n, String name) {
        Period p = value(n, name) == null ? null : Period.parse(value(n, name));
        return p == null || p.getDays() > 0 ? p : Period.ofMonths((int) p.toTotalMonths());
    }
}
