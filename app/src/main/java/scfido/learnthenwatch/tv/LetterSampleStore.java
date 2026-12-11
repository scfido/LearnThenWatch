package scfido.learnthenwatch.tv;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** One letter prompt per WAV. The containing directory is its training label. */
final class LetterSampleStore {
    static final int SAMPLE_RATE = 16000;
    static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    static final String ARCHIVE = "letter-samples.zip";
    private final Path root;

    LetterSampleStore(Path root) { this.root = root; }

    private List<Path> samples(char letter) throws IOException {
        List<Path> files = new ArrayList<>();
        Path dir = root.resolve(String.valueOf(letter));
        if (Files.notExists(dir)) return files;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir, "*.wav")) {
            for (Path entry : entries) if (Files.isRegularFile(entry)) files.add(entry);
        }
        Collections.sort(files);
        return files;
    }

    int[] counts() throws IOException {
        int[] counts = new int[ALPHABET.length()];
        for (int i = 0; i < counts.length; i++) {
            char letter = ALPHABET.charAt(i);
            removeIncomplete(root.resolve(String.valueOf(letter)), "recording-*.part");
            counts[i] = samples(letter).size();
        }
        return counts;
    }

    Path save(char letter, short[] pcm, int count) throws IOException {
        return writeTake(letter, pcm, count, null);
    }

    Path replace(char letter, short[] pcm, int count, Path previous) throws IOException {
        if (previous == null || !root.resolve(String.valueOf(letter)).equals(previous.getParent())
                || !previous.getFileName().toString().endsWith(".wav") || !Files.isRegularFile(previous))
            throw new IOException("Saved sample is unavailable");
        return writeTake(letter, pcm, count, previous);
    }

    private Path writeTake(char letter, short[] pcm, int count, Path previous) throws IOException {
        if (ALPHABET.indexOf(letter) < 0 || count <= 0 || count > pcm.length)
            throw new IllegalArgumentException("Invalid letter or audio length");
        Path dir = Files.createDirectories(root.resolve(String.valueOf(letter)));
        Path temporary = Files.createTempFile(dir, "recording-", ".part");
        try {
            int bytes = count * 2;
            ByteBuffer wav = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
            wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + bytes);
            wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
            wav.putInt(16).putShort((short) 1).putShort((short) 1); // fmt, PCM, mono
            wav.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort((short) 2).putShort((short) 16);
            wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
            wav.asShortBuffer().put(pcm, 0, count);
            Files.write(temporary, wav.array());
            if (previous != null)
                return Files.move(temporary, previous, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return Files.move(temporary, dir.resolve(UUID.randomUUID() + ".wav"));
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    int export(Path archive) throws IOException {
        int count = 0;
        StringBuilder manifest = new StringBuilder("path\tlabel\n");
        String prefix = archive.getFileName() + "-";
        removeIncomplete(archive.getParent(), prefix + "*.part");
        Path temporary = Files.createTempFile(archive.getParent(), prefix, ".part");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                for (char letter : ALPHABET.toCharArray()) {
                    for (Path wav : samples(letter)) {
                        String name = letter + "/" + wav.getFileName();
                        zip.putNextEntry(new ZipEntry(name));
                        Files.copy(wav, zip);
                        zip.closeEntry();
                        manifest.append(name).append('\t').append(letter).append('\n');
                        count++;
                    }
                }
                if (count == 0) throw new IOException("No samples to export");
                zip.putNextEntry(new ZipEntry("manifest.tsv"));
                zip.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            try {
                Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, archive, StandardCopyOption.REPLACE_EXISTING);
            }
            return count;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void removeIncomplete(Path directory, String pattern) throws IOException {
        if (Files.notExists(directory)) return;
        try (DirectoryStream<Path> partials = Files.newDirectoryStream(directory, pattern)) {
            for (Path partial : partials) Files.deleteIfExists(partial);
        }
    }

    void clear(Path archive) throws IOException {
        if (archive != null) {
            Files.deleteIfExists(archive);
            removeIncomplete(archive.getParent(), archive.getFileName() + "-*.part");
        }
        for (char letter : ALPHABET.toCharArray()) {
            removeIncomplete(root.resolve(String.valueOf(letter)), "recording-*.part");
            for (Path wav : samples(letter)) Files.delete(wav);
        }
    }
}
