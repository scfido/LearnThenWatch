package scfido.learnthenwatch.tv;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class LetterSampleStoreTest {
    private final LetterSampleStore.Session session = new LetterSampleStore.Session(1);
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private static LetterRecording.Clip recording(String label, int level) {
        LetterRecording.Clip clip = new LetterRecording.Clip(label, 3);
        clip.size = clip.samples.length - 3;
        for (int i = 0; i < clip.size; i++) clip.samples[i] = (short) (i % 2 == 0 ? level : -level);
        return clip;
    }

    @Test public void libraryRetakeAndDeletionAreScopedToOneChildOnePromptAndOneWav() throws Exception {
        Path root = folder.getRoot().toPath();
        LetterSampleStore store = new LetterSampleStore(root);
        SpellingPlan.Type type = SpellingPlan.Type.LIGHT;
        SpellingPlan prompt = new SpellingPlan(type, 1);
        LetterSampleStore.Session sibling = new LetterSampleStore.Session(2);
        LetterRecording.Clip first = recording(prompt.label, 390);
        Path target = store.save(session, prompt, first.samples, first.size);
        Path other = store.save(sibling, prompt, first.samples, first.size);
        byte[] original = Files.readAllBytes(target);
        for (int i = 0; i <= type.target; i++)
            if (i != 1) store.save(session, new SpellingPlan(type, i), first.samples, first.size);
        LetterSampleStore.Library library = store.library();
        LetterSampleStore.Take take = library.takes(1, type, 1).get(0);
        assertEquals(first.size, store.read(take).size);
        assertEquals(-390, store.read(take).samples[1]);
        LetterRecording.Clip replacement = recording(prompt.label, 700);
        assertThrows(java.io.IOException.class, () -> store.replace(sibling, take, replacement));
        assertThrows(java.io.IOException.class, () -> store.replace(session, take, recording("APPLE", 700)));
        assertThrows(java.io.IOException.class, () -> store.replace(session, take, recording(prompt.label, 0)));
        assertArrayEquals(original, Files.readAllBytes(target));
        store.replace(new LetterSampleStore.Session(1), take, replacement);
        library = store.library();
        assertEquals(32, library.size());
        assertEquals(31, library.progress.count(1, type));
        assertEquals(700, store.read(library.takes(1, type, 1).get(0)).samples[0]);
        assertArrayEquals(original, Files.readAllBytes(other));
        store.delete(library.takes(1, type, 1).get(0));
        library = new LetterSampleStore(root).library();
        assertEquals(1, library.progress.first(1, type).number);
        assertEquals(60, library.progress.limit(1, type));
        assertEquals(1, library.takes(1, type, 30).size());
        assertTrue(library.takes(1, type, 1).isEmpty());
        assertFalse(Files.exists(target));
        assertArrayEquals(original, Files.readAllBytes(other));
        assertEquals(31, store.export(root.resolve("after.zip")));
    }

    @Test public void quickTakesRemainIndividuallyPlayableAndLegacyIsNotAttributedToAChild() throws Exception {
        Path root = folder.getRoot().toPath();
        LetterSampleStore store = new LetterSampleStore(root);
        store.saveQuick(session, 'A', recording("A", 300));
        Path older = store.save(session, 'A', new short[]{10, -10}, 2);
        Files.setLastModifiedTime(older, java.nio.file.attribute.FileTime.fromMillis(1000));
        Files.copy(older, older.resolveSibling("legacy.wav"));
        LetterSampleStore.Library library = store.library();
        assertEquals(3, library.size());
        assertEquals(0, library.startLetter(2));
        assertEquals(1, library.startLetter(1));
        assertEquals(1, library.takes(0, null, 0).size());
        assertEquals(2, library.takes(1, null, 0).size());
        assertEquals(300, store.read(library.takes(1, null, 0).get(0)).samples[0]);
        LetterSampleStore.Take take = library.takes(1, null, 0).get(1);
        assertEquals(10, store.read(take).samples[0]);
        assertThrows(java.io.IOException.class, () -> new LetterSampleStore(root.resolve("foreign")).delete(take));
        store.delete(take);
        assertFalse(Files.exists(older));
        assertEquals(2, store.library().size());
        assertThrows(java.io.IOException.class, () -> store.read(take));
        store.save(session, 'B', new short[]{10, -10}, 2);
        Path broken = root.resolve("B").resolve("bad.wav");
        Files.write(broken, new byte[400]);
        assertThrows(java.io.IOException.class, () -> store.read(store.library().takes(0, null, 1).get(0)));
    }

    @Test public void repeatedLettersHaveIndependentRecordingsAndMatchingTrainingLabels() throws Exception {
        Path root = folder.getRoot().toPath();
        Path samples = root.resolve("takes"), zip = root.resolve("letter-samples.zip");
        LetterSampleStore store = new LetterSampleStore(samples);
        short[] pcm = {123, -456, 789, 0}; // Last slot was not recorded.
        store.save(session, 'B', pcm, 3);
        store.save(session, 'B', pcm, 3);
        store.save(session, 'Z', pcm, 3);
        LetterSampleStore reopened = new LetterSampleStore(samples);
        assertEquals(2, reopened.counts()[1]);
        assertEquals(1, reopened.counts()[25]);
        assertEquals(3, reopened.export(zip));
        try (ZipFile pack = new ZipFile(zip.toFile())) {
            String[] rows = new String(read(pack, "manifest.tsv"), StandardCharsets.UTF_8).trim().split("\n");
            assertEquals("path\tlabel", rows[0]);
            assertEquals(4, rows.length);
            assertNotEquals(rows[1], rows[2]);
            for (int i = 1; i < rows.length; i++) {
                String[] fields = rows[i].split("\t");
                assertEquals(i <= 2 ? "B" : "Z", fields[1]);
                assertTrue(fields[0].startsWith(fields[1] + "/"));
                byte[] wav = read(pack, fields[0]);
                ByteBuffer header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
                assertEquals(50, wav.length);
                assertEquals("RIFF", new String(wav, 0, 4, StandardCharsets.US_ASCII));
                assertEquals("WAVEfmt ", new String(wav, 8, 8, StandardCharsets.US_ASCII));
                assertEquals(wav.length - 8, header.getInt(4));
                assertEquals(1, header.getShort(20));
                assertEquals(1, header.getShort(22));
                assertEquals(16000, header.getInt(24));
                assertEquals(16, header.getShort(34));
                assertEquals(6, header.getInt(40));
                assertEquals(-456, header.getShort(46));
            }
        }
        store.clear(zip);
        assertFalse(Files.exists(zip));
        assertEquals(0, reopened.counts()[1]);
    }

    @Test public void invalidLabelOrEmptyTakeCannotCreateSamples() {
        LetterSampleStore store = new LetterSampleStore(folder.getRoot().toPath());
        assertThrows(IllegalArgumentException.class, () -> store.save(session, '/', new short[]{1}, 1));
        assertThrows(IllegalArgumentException.class, () -> store.save(session, 'A', new short[]{1}, 0));
    }

    @Test public void redoingOneTakeKeepsItsLabelAndReplacesOnlyThatWav() throws Exception {
        LetterSampleStore store = new LetterSampleStore(folder.getRoot().toPath());
        Path first = store.save(session, 'C', new short[]{1, 2}, 2);
        Path last = store.save(session, 'C', new short[]{3, 4}, 2);
        byte[] firstAudio = Files.readAllBytes(first);
        assertEquals(last, store.replace('C', new short[]{-1200, 1200, 0}, 3, last));
        assertEquals(2, store.counts()[2]);
        assertArrayEquals(firstAudio, Files.readAllBytes(first));
        byte[] replaced = Files.readAllBytes(last);
        assertEquals(-1200, ByteBuffer.wrap(replaced).order(ByteOrder.LITTLE_ENDIAN).getShort(44));
        assertThrows(java.io.IOException.class, () -> store.replace('D', new short[]{1}, 1, last));
        assertThrows(IllegalArgumentException.class, () -> store.replace('C', new short[]{1}, 0, last));
        assertArrayEquals(replaced, Files.readAllBytes(last));
    }

    @Test public void timedWindowSkipsSilenceConstantOffsetAndClicksButKeepsSpeechLevelAudio() {
        LetterRecording.Clip clip = new LetterRecording.Clip("T", 3);
        int frame = LetterRecording.RATE / 50;
        short[] input = new short[frame];
        java.util.Arrays.fill(input, (short) 500);
        clip.append(input, input.length);
        input[0] = 32000;
        clip.append(input, input.length);
        assertFalse(clip.hasSound());
        for (int i = 0; i < frame; i++) input[i] = (short) (200 * Math.sin(2 * Math.PI * i / 32));
        for (int i = 0; i < 3; i++) clip.append(input, input.length);
        assertTrue(clip.hasSound());
        assertEquals("T", clip.label);
        clip.append(new short[clip.samples.length], clip.samples.length);
        assertEquals(3 * LetterRecording.RATE, clip.size);
        assertTrue(clip.hasSound());
    }

    @Test public void mixedArchivePreservesOldTakesSessionsRepeatedLettersAndEmptyLabels() throws Exception {
        Path root = folder.getRoot().toPath();
        Path zip = root.resolve("letter-samples.zip");
        LetterSampleStore store = new LetterSampleStore(root);
        short[] pcm = new short[16000 * 5];
        pcm[123] = -789;
        Path quick = store.save(session, 'B', pcm, 16000);
        Files.copy(quick, quick.resolveSibling(java.util.UUID.randomUUID() + ".wav"));
        SpellingPlan word = new SpellingPlan(SpellingPlan.Type.WORD, 0);
        assertEquals("APPLE", word.label);
        Path original = store.save(session, word, pcm, pcm.length);
        Path part = Files.createTempFile(original.getParent(), "recording-", ".part");
        LetterSampleStore.Session next = new LetterSampleStore.Session(1);
        store.save(next, new SpellingPlan(SpellingPlan.Type.NOISE, 2), new short[16000], 16000);
        store.save(new LetterSampleStore.Session(2), word, pcm, 64000);

        LetterSampleStore reopened = new LetterSampleStore(root);
        SpellingPlan.Progress progress = reopened.progress();
        assertFalse(Files.exists(part));
        assertEquals(3, progress.total());
        assertEquals(1, progress.first(1, word.type).number);
        assertEquals(1, progress.first(2, word.type).number);
        assertEquals(0, progress.first(1, SpellingPlan.Type.NOISE).number);
        assertEquals(1, progress.count(1, SpellingPlan.Type.NOISE));
        assertEquals(2, reopened.counts()[1]);
        assertEquals(5, reopened.export(zip));
        try (ZipFile pack = new ZipFile(zip.toFile())) {
            String[] manifest = new String(read(pack, "manifest.tsv"), StandardCharsets.UTF_8).split("\n");
            String[] table = new String(read(pack, "training.tsv"), StandardCharsets.UTF_8).split("\n");
            assertEquals(6, table.length);
            assertEquals(6, manifest.length);
            assertEquals("path\tlabel\tspeaker\tsession\ttype\tprompt\tduration_ms", table[0]);
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 1; i < table.length; i++) {
                String[] row = table[i].split("\t", -1);
                assertEquals(7, row.length);
                assertEquals(manifest[i], row[0] + "\t" + row[1]);
                assertTrue(seen.add(row[4] + row[2]));
                byte[] wav = read(pack, row[0]);
                assertEquals(44 + Integer.parseInt(row[6]) * 32, wav.length);
                if (row[4].equals("legacy")) {
                    assertEquals("unknown", row[2]);
                    assertEquals("unknown", row[3]);
                    assertEquals("B", row[1]);
                } else if (row[4].equals("noise")) {
                    assertEquals("", row[1]);
                    assertEquals("3", row[5]);
                    assertEquals(next.prefix, row[2] + "_" + row[3] + "_");
                } else {
                    if (row[2].equals("s01")) assertEquals(session.prefix, row[2] + "_" + row[3] + "_");
                    if (row[4].equals("word")) {
                        assertEquals("APPLE", row[1]);
                        assertEquals("1", row[5]);
                        assertTrue(row[0].startsWith("ctc/"));
                        assertEquals(row[2].equals("s01") ? "5000" : "4000", row[6]);
                        assertEquals(-789, ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).getShort(44 + 246));
                    }
                }
            }
            assertTrue(seen.containsAll(java.util.Arrays.asList("legacyunknown", "quicks01", "words01", "words02", "noises01")));
        }
        reopened.clear(zip);
        assertFalse(Files.exists(zip));
        assertEquals(0, store.progress().total());
        assertEquals(0, store.counts()[1]);
    }

    private static byte[] read(ZipFile pack, String name) throws Exception {
        try (InputStream in = pack.getInputStream(pack.getEntry(name))) { return in.readAllBytes(); }
    }
}
