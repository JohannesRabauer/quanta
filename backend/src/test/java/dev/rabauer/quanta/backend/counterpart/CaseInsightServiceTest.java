package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CaseInsightService.Item;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseCheckView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.DocumentView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.NoteView;
import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CaseInsightServiceTest {

    private static final long CASE = 7;
    private static final LocalDate DAY = LocalDate.of(2026, 3, 1);

    private final CaseAssistant assistant = mock(CaseAssistant.class);
    private final CaseInsightService service = new CaseInsightService();
    private final List<DocumentView> documents = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service.assistant = assistant;
        service.repository = mock(CounterpartRepository.class);
        service.extractions = mock(ExtractionRepository.class);
        service.counterpart = mock(CounterpartService.class);
        service.maxChars = 9000;
        when(service.counterpart.names()).thenReturn(List.of("Mara Vogt"));
        when(service.repository.findCase(CASE)).thenReturn(new CaseView(CASE, "Lindner", "Kaution", false, 0, null, null, Instant.EPOCH));
        when(service.repository.documentsOf(CASE)).thenReturn(documents);
        when(service.repository.notesOf(CASE)).thenReturn(List.of(new NoteView(1, NoteKind.CALL, DAY.plusDays(3), "Frau Berg sagt, die Kaution ist unterwegs.")));
    }

    private void letter(String path, int day, boolean mine, String text) {
        documents.add(new DocumentView(path, CASE, DAY.plusDays(day), mine, null, List.of(), false, true));
        Extraction e = new Extraction();
        e.text = text;
        when(service.extractions.findById(path)).thenReturn(e);
    }

    @Test
    void showsOnlyPointsWithProof() {
        letter("/a", 0, false, "Wir überweisen die Kaution von 1.200 Euro bis zum 31.03.2026.");
        when(assistant.answer(anyString(), contains("written by them"), anyString())).thenReturn(new CaseAssistant.Reply(List.of(
                new CaseAssistant.Point("Wir überweisen die Kaution von 1.200 Euro", "They promised 1,200 euros."),
                new CaseAssistant.Point("Die Kaution wurde einbehalten.", "They kept it."),
                new CaseAssistant.Point("die Kaution ist unterwegs", "On the phone they said it was sent."))));

        var answer = service.ask(CASE, "What about the deposit?").orElseThrow();
        assertEquals(List.of("They promised 1,200 euros.", "On the phone they said it was sent."),
                answer.points().stream().map(CounterpartViews.AnswerPoint::statement).toList());
        assertEquals("/a", answer.points().getFirst().source().path());
        assertNull(answer.points().getLast().source().path());
        assertTrue(service.ask(99, "What about it?").isEmpty());
    }

    @Test
    void listsQuestionsWithoutAProvenAnswer() {
        letter("/me", 0, true, "Wann kommt die Abrechnung? Wer ist mein Ansprechpartner? Warum fehlen 200 Euro?");
        letter("/them", 5, false, "Danke für Ihre Nachricht. Ihre Ansprechpartnerin ist Frau Berg.");
        when(assistant.answered(contains("Abrechnung"), anyString())).thenReturn(new CaseAssistant.QuestionCheck("", CaseAssistant.Verdict.NOT_ANSWERED));
        when(assistant.answered(contains("Ansprechpartner"), anyString())).thenReturn(new CaseAssistant.QuestionCheck("Ihre Ansprechpartnerin ist Frau Berg.", CaseAssistant.Verdict.ANSWERED));
        when(assistant.answers(contains("Ansprechpartner"), anyString())).thenReturn(new CaseAssistant.AnswerCheck("", "", CaseAssistant.Verdict.ANSWERED));
        when(assistant.answered(contains("200"), anyString())).thenReturn(new CaseAssistant.QuestionCheck("Das liegt an den Reparaturen.", CaseAssistant.Verdict.ANSWERED));

        var questions = service.check(CASE).orElseThrow().questions();
        assertEquals(3, questions.size());
        assertNull(questions.get(0).answer());
        assertFalse(questions.get(0).unsure());
        assertEquals("/them", questions.get(1).answer().path());
        assertNull(questions.get(2).answer(), "an answer nobody can show is no answer");
        assertTrue(questions.get(2).unsure());
    }

    @Test
    void aSentenceOnTheTopicIsNotYetAnAnswer() {
        letter("/me", 0, true, "Können Sie mir die Abrechnung schicken?");
        letter("/them", 5, false, "Sie erhalten 900 Euro.");
        when(assistant.answered(anyString(), anyString())).thenReturn(new CaseAssistant.QuestionCheck("Sie erhalten 900 Euro.", CaseAssistant.Verdict.ANSWERED));
        when(assistant.answers(anyString(), contains("900"))).thenReturn(new CaseAssistant.AnswerCheck("statement", "amount", CaseAssistant.Verdict.NOT_ANSWERED));
        assertNull(service.check(CASE).orElseThrow().questions().getFirst().answer());
    }

    @Test
    void withoutALaterLetterNoModelIsNeeded() {
        letter("/them", 0, false, "Guten Tag, wir melden uns.");
        letter("/me", 5, true, "Wann kommt die Abrechnung?");
        assertNull(service.check(CASE).orElseThrow().questions().getFirst().answer());
        verify(assistant, never()).answered(any(), any());
    }

    @Test
    void contradictionsNeedTwoLettersAndASecondLook() {
        letter("/a", 0, false, "Sie erhalten 1.200 Euro zurück. Die Prüfung dauert zwei Wochen.");
        letter("/b", 9, false, "Sie erhalten 900 Euro zurück. Die Prüfung ist beendet.");
        when(assistant.changes(anyString())).thenReturn(new CaseAssistant.Changes(List.of(
                new CaseAssistant.Change("Betrag", "Sie erhalten 900 Euro zurück.", "Sie erhalten 1.200 Euro zurück."), // wrong order
                new CaseAssistant.Change("Prüfung", "Die Prüfung dauert zwei Wochen.", "Die Prüfung ist beendet."),
                new CaseAssistant.Change("Same letter", "Sie erhalten 1.200 Euro zurück.", "Die Prüfung dauert zwei Wochen."),
                new CaseAssistant.Change("Invented", "Sie erhalten nichts zurück.", "Sie erhalten 900 Euro zurück."))));
        when(assistant.fits(contains("1.200"), contains("900"))).thenReturn(new CaseAssistant.FitCheck("", "", CaseAssistant.Fit.CONTRADICTION));
        when(assistant.fits(contains("dauert"), anyString())).thenReturn(new CaseAssistant.FitCheck("", "", CaseAssistant.Fit.BOTH_CAN_BE_TRUE));

        CaseCheckView check = service.check(CASE).orElseThrow();
        assertEquals(1, check.changes().size());
        assertEquals("/a", check.changes().getFirst().earlier().path());
        assertEquals("/b", check.changes().getFirst().later().path());
    }

    @Test
    void findsQuestionsInMails() {
        assertEquals(List.of("Wann kommt das Geld?", "Wer ist zuständig?"), CaseInsightService.questionsIn(
                "From: a@b.example\nSubject: Was ist los hier?\n\nHallo, wie geht es Ihnen? Wann kommt das Geld?\n- Wer ist zuständig?\nGruß"));
    }

    @Test
    void longRecordsAreCutFairlyAndByRelevance() {
        Item about = new Item("/a", DAY, false, "Zählerstand Strom " + "x".repeat(3000));
        Item other = new Item("/b", DAY.plusDays(1), false, "Müllabfuhr " + "y".repeat(3000));
        Item brief = new Item("/c", DAY.plusDays(2), false, "kurz");
        assertEquals(List.of(about), CaseInsightService.choose(List.of(about, other), "Wie war der Zählerstand?", 250));
        String text = CaseInsightService.render(List.of(about, other, brief), 1000);
        assertTrue(text.length() < 1300 && text.contains("kurz") && text.contains("Müllabfuhr"), text);
    }
}
