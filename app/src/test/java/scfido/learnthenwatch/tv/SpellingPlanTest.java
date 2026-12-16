package scfido.learnthenwatch.tv;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;
import static scfido.learnthenwatch.tv.SpellingPlan.Type.*;

public class SpellingPlanTest {
    @Test public void fullPlanIsStableAndUsesWholeAlphabetAndUnbrokenLabels() {
        int count = 0;
        Set<String> words = new HashSet<>();
        Set<Character> repeated = new HashSet<>();
        for (SpellingPlan.Type type : SpellingPlan.Type.values()) {
            for (int n = 0; n < type.target; n++) {
                SpellingPlan prompt = new SpellingPlan(type, n);
                assertEquals(prompt.label, new SpellingPlan(type, n).label);
                assertTrue(prompt.seconds() >= 4 && prompt.seconds() <= 17);
                if (type != LIGHT) count++;
                if (type == NOISE) {
                    assertEquals("", prompt.label);
                    assertFalse(prompt.display().isEmpty());
                    continue;
                }
                assertTrue(prompt.label.matches("[A-Z]{1,10}"));
                assertEquals(prompt.label, prompt.display().replace(" ", ""));
                int length = prompt.label.length();
                switch (type) {
                    case LIGHT: assertTrue(length >= 3 && length <= 6); break;
                    case SINGLE: assertEquals(1, length); break;
                    case PAIR: assertEquals(2, length); break;
                    case TRIPLE: assertEquals(3, length); break;
                    case SHORT: assertTrue(length >= 4 && length <= 6); break;
                    case LONG: assertTrue(length >= 7 && length <= 10); break;
                    case WORD: words.add(prompt.label); break;
                    case REPEAT:
                        assertTrue(prompt.label.matches(".*([A-Z])\\1.*"));
                        if (length == 2) repeated.add(prompt.label.charAt(0));
                        break;
                    case SIMILAR: assertNotEquals(prompt.label.charAt(0), prompt.label.charAt(1)); break;
                }
            }
        }
        assertEquals(1060, count);
        assertEquals(26, repeated.size());
        assertEquals(100, words.size());
        assertTrue(words.containsAll(Arrays.asList("APPLE", "BOOK", "HELLO")));
        for (int start = 0; start < SINGLE.target; start += 26) {
            Set<String> round = new HashSet<>();
            for (int n = 0; n < 26; n++) round.add(new SpellingPlan(SINGLE, start + n).label);
            assertEquals(26, round.size());
        }
    }

    @Test public void skipWrapsToGapsAndNewRoundOnlyStartsOnceAllAreSaved() {
        SpellingPlan.Progress progress = new SpellingPlan.Progress();
        SpellingPlan first = progress.first(1, PAIR);
        SpellingPlan task = progress.next(1, first);
        assertEquals(1, task.number);
        assertEquals(0, progress.count(1, PAIR));
        for (int n = 1; n < PAIR.target; n++) {
            assertEquals(n, task.number);
            progress.add(1, PAIR, task.number);
            task = progress.next(1, task);
        }
        assertEquals(0, task.number);
        assertEquals(0, progress.next(1, task).number);
        progress.add(1, PAIR, 0);
        assertEquals(PAIR.target, progress.next(1, task).number);
        assertEquals(PAIR.target, progress.first(1, PAIR).number);
        assertEquals(0, progress.first(2, PAIR).number);
        assertEquals(0, progress.first(1, REPEAT).number);
    }

    @Test public void reviewUsesActualPcmDurationAndOnlyNoiseTasksAcceptSilence() {
        LetterRecording.Clip noise = new LetterRecording.Clip("", 4);
        assertNotNull(noise.reviewProblem());
        noise.append(new short[16000], 16000);
        assertNull(noise.reviewProblem());

        LetterRecording.Clip spoken = new LetterRecording.Clip("APPLE", 10);
        spoken.append(new short[32000], 32000);
        assertNotNull(spoken.reviewProblem());
        short[] sound = new short[16000];
        for (int i = 0; i < sound.length; i++) sound[i] = (short) (i % 2 == 0 ? 200 : -200);
        spoken.append(sound, sound.length);
        assertNull(spoken.reviewProblem());
        LetterRecording.Clip clipped = new LetterRecording.Clip("ABCDEFGHIJ", 17);
        clipped.append(sound, sound.length);
        assertNotNull(clipped.reviewProblem());
        for (int i = 0; i < 15; i++) clipped.append(sound, sound.length);
        assertEquals(16 * LetterRecording.RATE, clipped.size);
        assertNull(clipped.reviewProblem());
    }
}
