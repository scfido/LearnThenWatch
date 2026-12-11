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
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void repeatedLettersHaveIndependentRecordingsAndMatchingTrainingLabels() throws Exception {
        Path root = folder.getRoot().toPath();
        Path samples = root.resolve("takes"), zip = root.resolve("letter-samples.zip");
        LetterSampleStore store = new LetterSampleStore(samples);
        short[] pcm = {123, -456, 789, 0}; // Last slot was not recorded.
        store.save('B', pcm, 3);
        store.save('B', pcm, 3);
        store.save('Z', pcm, 3);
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
        assertThrows(IllegalArgumentException.class, () -> store.save('/', new short[]{1}, 1));
        assertThrows(IllegalArgumentException.class, () -> store.save('A', new short[]{1}, 0));
    }

    @Test public void redoingOneTakeKeepsItsLabelAndReplacesOnlyThatWav() throws Exception {
        LetterSampleStore store = new LetterSampleStore(folder.getRoot().toPath());
        Path first = store.save('C', new short[]{1, 2}, 2);
        Path last = store.save('C', new short[]{3, 4}, 2);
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
        LetterRecording.Clip clip = new LetterRecording.Clip('T');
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
        assertEquals('T', clip.label);
        clip.append(new short[clip.samples.length], clip.samples.length);
        assertEquals(3 * LetterRecording.RATE, clip.size);
        assertTrue(clip.hasSound());
    }

    private static byte[] read(ZipFile pack, String name) throws Exception {
        try (InputStream in = pack.getInputStream(pack.getEntry(name))) { return in.readAllBytes(); }
    }
}
