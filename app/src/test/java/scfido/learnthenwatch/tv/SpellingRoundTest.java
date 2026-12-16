package scfido.learnthenwatch.tv;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static scfido.learnthenwatch.tv.SpellingPlan.Type.*;

public class SpellingRoundTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final LetterSampleStore.Session owner = new LetterSampleStore.Session(1);
    private final LetterSampleStore.Library library = new LetterSampleStore.Library();
    private final SpellingPlan.Progress progress = library.progress;

    private SpellingRound nextRound() {
        return new SpellingRound(progress.groups(1, progress.first(1, LIGHT), false));
    }

    @Test public void choosingOneLightRowDoesNotStartItsNeighbours() {
        SpellingPlan item = new SpellingPlan(LIGHT, 1);
        SpellingRound one = new SpellingRound(java.util.Collections.singletonList(item), true);
        assertFalse(one.continuous());
        assertEquals(item.seconds(), one.seconds());
        assertNull(one.capture(audio(one, 500)));
        assertFalse(one.advance());
        assertEquals("BNXYQ", one.current().clip.label);
        assertEquals(1, one.accepted());
    }

    private LetterRecording.Clip audio(SpellingRound round, int amplitude) {
        LetterRecording.Clip clip = new LetterRecording.Clip(round.current().prompt.label, round.seconds());
        clip.size = clip.samples.length;
        for (int i = 0; i < LetterRecording.RATE; i++)
            clip.samples[i] = (short) (i % 2 == 0 ? amplitude : -amplitude);
        return clip;
    }

    @Test public void sixHoldsCoverBothAlphabetsAndExportThirtyIndependentWavs() throws Exception {
        Path root = folder.getRoot().toPath();
        LetterSampleStore store = new LetterSampleStore(root);
        int allSeconds = 0;
        for (int n = 0; n < 6; n++) {
            SpellingRound round = nextRound();
            assertEquals(5, round.size());
            StringBuilder letters = new StringBuilder();
            int seconds = 0;
            do {
                assertTrue(round.continuous());
                seconds += round.seconds();
                SpellingPlan prompt = round.current().prompt;
                letters.append(prompt.label);
                assertNull(round.capture(audio(round, 500 + prompt.number)));
            } while (round.advance());
            assertTrue(seconds <= 31);
            allSeconds += 3 + seconds;
            if (n < 2) {
                char[] alphabet = letters.toString().toCharArray();
                Arrays.sort(alphabet);
                assertEquals(LetterSampleStore.ALPHABET, new String(alphabet));
                assertEquals(31, seconds);
            }
            round.review();
            assertEquals(5, round.accepted());
            assertEquals(n * 5, store.progress().total());
            round.committed(round.save(store, owner), library);
            assertEquals(0, round.accepted());
        }
        assertEquals(178, allSeconds);
        assertEquals(30, new LetterSampleStore(root).progress().first(1, LIGHT).number);
        assertEquals(0, progress.first(2, LIGHT).number);
        assertEquals(0, progress.count(1, WORD));
        Path zip = root.resolve("all.zip");
        assertEquals(30, store.export(zip));
        try (ZipFile pack = new ZipFile(zip.toFile())) {
            String table = new String(pack.getInputStream(pack.getEntry("training.tsv")).readAllBytes(), StandardCharsets.UTF_8);
            String[] rows = table.split("\n");
            assertEquals(31, rows.length);
            for (int i = 1; i < rows.length; i++) {
                String[] row = rows[i].split("\t");
                assertEquals("light", row[4]);
                int number = Integer.parseInt(row[5]) - 1;
                SpellingPlan prompt = new SpellingPlan(LIGHT, number);
                assertEquals(prompt.label, row[1]);
                byte[] wav = pack.getInputStream(pack.getEntry(row[0])).readAllBytes();
                assertEquals(500 + number, ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).getShort(44));
                assertEquals(SpellingRound.groupSeconds(prompt) * 1000, Integer.parseInt(row[6]));
            }
        }
    }

    @Test public void onlyMissedGroupsReturnAfterSilenceClippingOrEarlyStop() throws Exception {
        SpellingRound round = nextRound();
        assertNull(round.capture(audio(round, 500)));
        assertTrue(round.advance());
        assertNotNull(round.capture(audio(round, 0)));
        assertTrue(round.advance());
        LetterRecording.Clip clipped = audio(round, 500);
        clipped.size -= 2 * LetterRecording.RATE;
        assertNotNull(round.capture(clipped));
        assertTrue(round.advance());
        assertNull(round.capture(audio(round, 600)));
        assertTrue(round.advance());
        // Stop before the last group finishes.
        round.review();
        assertEquals(2, round.accepted());
        assertFalse(round.advance());
        LetterSampleStore store = new LetterSampleStore(folder.getRoot().toPath());
        round.committed(round.save(store, owner), library);
        SpellingRound retry = nextRound();
        assertEquals(3, retry.size());
        assertEquals(1, retry.group(0).prompt.number);
        assertEquals(2, retry.group(1).prompt.number);
        assertEquals(4, retry.group(2).prompt.number);
        do {
            assertNull(retry.capture(audio(retry, 500)));
        } while (retry.advance());
        retry.review();
        retry.select(1);
        retry.discard();
        retry.committed(retry.save(store, owner), library);
        assertEquals(1, nextRound().size());
        assertEquals(2, nextRound().current().prompt.number);
    }

    @Test public void retakeTouchesOnlySelectedGroupAndBadRetakePreservesOriginal() {
        SpellingRound round = new SpellingRound(progress.groups(1, progress.first(1, WORD), true));
        assertEquals(5, round.size());
        do {
            assertNull(round.capture(audio(round, 500)));
        } while (round.advance());
        round.review();
        round.select(1);
        assertEquals("BOOK", round.current().prompt.label);
        assertFalse(round.continuous());
        LetterRecording.Clip old = round.current().clip;
        assertNotNull(round.capture(audio(round, 0)));
        assertSame(old, round.current().clip);
        assertNull(round.capture(audio(round, 800)));
        assertFalse(round.advance());
        assertEquals(500, round.group(0).clip.samples[0]);
        assertEquals(800, round.group(1).clip.samples[0]);
        assertEquals(500, round.group(2).clip.samples[0]);
        round.select(0);
        assertThrows(IllegalStateException.class, () -> round.capture(old));
        assertEquals(1, progress.groups(1, progress.first(1, WORD), false).size());
        assertEquals(2, progress.groups(1, new SpellingPlan(WORD, WORD.target - 2), true).size());
    }

    @Test public void partialWriteCanRetryWithoutDuplicatingOrReplacingEarlierGroups() throws Exception {
        Path root = folder.getRoot().toPath();
        LetterSampleStore store = new LetterSampleStore(root);
        SpellingRound round = nextRound();
        do {
            assertNull(round.capture(audio(round, 500)));
        } while (round.advance());
        round.review();
        Path blocked = Files.createDirectories(root.resolve("ctc").resolve(owner.prefix + "LIGHT_3_" + round.group(2).prompt.label + ".wav"));
        List<SpellingRound.Group> confirmed = round.save(store, owner);
        assertEquals(2, confirmed.size());
        round.committed(confirmed, library);
        assertEquals(3, round.accepted());
        assertEquals(2, round.current().prompt.number);
        assertEquals(2, store.progress().total());
        Files.delete(blocked);
        round.committed(round.save(store, owner), library);
        assertEquals(5, store.progress().total());
        assertEquals(5, nextRound().current().prompt.number);
    }
}
