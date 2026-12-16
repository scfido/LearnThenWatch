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
import java.util.Locale;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The WAV filename commits the label and session together with the audio, with no sidecar to lose. */
final class LetterSampleStore {
    static final int SAMPLE_RATE = 16000;
    static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    static final String ARCHIVE = "letter-samples.zip";
    private static final String TRAINING = "ctc";
    private final Path root;

    static final class Session {
        final int speaker;
        final String prefix;

        Session(int speaker) {
            if (speaker < 1 || speaker > 99) throw new IllegalArgumentException("Invalid speaker");
            this.speaker = speaker;
            prefix = String.format(Locale.ROOT, "s%02d_%s_", speaker, UUID.randomUUID());
        }
    }

    LetterSampleStore(Path root) { this.root = root; }

    private List<Path> samples(String folder) throws IOException {
        List<Path> files = new ArrayList<>();
        Path dir = root.resolve(folder);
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
            String letter = String.valueOf(ALPHABET.charAt(i));
            removeIncomplete(root.resolve(letter), "recording-*.part");
            counts[i] = samples(letter).size();
        }
        return counts;
    }

    // The saved text is authoritative even if a future app version generates different prompts.
    private static final class Entry {
        final String speaker, session, type, label;
        final int number;

        Entry(Path path, String folder) throws IOException {
            String name = path.getFileName().toString();
            String[] parts = name.substring(0, name.length() - 4).split("_", -1);
            boolean planned = TRAINING.equals(folder);
            if (!planned && parts.length == 1) {
                speaker = session = "unknown";
                type = "legacy";
                label = folder;
                number = 0;
                return;
            }
            if (parts.length != (planned ? 5 : 3) || !parts[0].matches("s[0-9]{2}")
                    || parts[0].equals("s00") || !parts[1].matches("[0-9a-f-]{36}"))
                throw new IOException("Invalid sample name");
            speaker = parts[0];
            session = parts[1];
            if (planned) {
                try {
                    SpellingPlan.Type exercise = SpellingPlan.Type.valueOf(parts[2]);
                    type = exercise.name();
                    number = Integer.parseInt(parts[3]);
                    label = parts[4];
                    if (number < 1 || number > 1000000 ||
                            !(exercise == SpellingPlan.Type.NOISE ? label.isEmpty() : label.matches("[A-Z]{1,10}")))
                        throw new IOException("Invalid exercise or label");
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("Invalid exercise", invalid);
                }
            } else {
                type = "quick";
                number = 0;
                label = folder;
            }
        }
    }

    SpellingPlan.Progress progress() throws IOException {
        removeIncomplete(root.resolve(TRAINING), "recording-*.part");
        SpellingPlan.Progress progress = new SpellingPlan.Progress();
        for (Path wav : samples(TRAINING)) {
            Entry entry = new Entry(wav, TRAINING);
            progress.add(Integer.parseInt(entry.speaker.substring(1)), SpellingPlan.Type.valueOf(entry.type), entry.number - 1);
        }
        return progress;
    }

    Path save(Session session, SpellingPlan prompt, short[] pcm, int count) throws IOException {
        String name = session.prefix + prompt.type.name() + "_" + (prompt.number + 1) + "_" + prompt.label + ".wav";
        return writeTake(root.resolve(TRAINING).resolve(name), pcm, count, false);
    }

    Path save(Session session, char letter, short[] pcm, int count) throws IOException {
        if (ALPHABET.indexOf(letter) < 0) throw new IllegalArgumentException("Invalid letter");
        String name = session.prefix + UUID.randomUUID() + ".wav";
        return writeTake(root.resolve(String.valueOf(letter)).resolve(name), pcm, count, false);
    }

    Path replace(char letter, short[] pcm, int count, Path previous) throws IOException {
        if (ALPHABET.indexOf(letter) < 0 || previous == null ||
                !root.resolve(String.valueOf(letter)).equals(previous.getParent())
                || !previous.getFileName().toString().endsWith(".wav") || !Files.isRegularFile(previous))
            throw new IOException("Saved sample is unavailable");
        return writeTake(previous, pcm, count, true);
    }

    private Path writeTake(Path file, short[] pcm, int count, boolean replace) throws IOException {
        if (count <= 0 || count > pcm.length) throw new IllegalArgumentException("Invalid audio length");
        Path dir = Files.createDirectories(file.getParent());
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
            if (replace)
                return Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return Files.move(temporary, file);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static List<String> folders() {
        List<String> result = new ArrayList<>();
        for (char letter : ALPHABET.toCharArray()) result.add(String.valueOf(letter));
        result.add(TRAINING);
        return result;
    }

    int export(Path archive) throws IOException {
        int count = 0;
        StringBuilder manifest = new StringBuilder("path\tlabel\n");
        StringBuilder training = new StringBuilder("path\tlabel\tspeaker\tsession\ttype\tprompt\tduration_ms\n");
        String prefix = archive.getFileName() + "-";
        removeIncomplete(archive.getParent(), prefix + "*.part");
        Path temporary = Files.createTempFile(archive.getParent(), prefix, ".part");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                for (String folder : folders()) {
                    for (Path wav : samples(folder)) {
                        Entry entry = new Entry(wav, folder);
                        String name = folder + "/" + wav.getFileName();
                        zip.putNextEntry(new ZipEntry(name));
                        long bytes = Files.copy(wav, zip);
                        zip.closeEntry();
                        manifest.append(name).append('\t').append(entry.label).append('\n');
                        training.append(name).append('\t').append(entry.label).append('\t').append(entry.speaker)
                                .append('\t').append(entry.session).append('\t').append(entry.type.toLowerCase(Locale.ROOT))
                                .append('\t').append(entry.number).append('\t').append((bytes - 44) * 500 / SAMPLE_RATE).append('\n');
                        count++;
                    }
                }
                if (count == 0) throw new IOException("No samples to export");
                writeTable(zip, "manifest.tsv", manifest);
                writeTable(zip, "training.tsv", training);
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

    private static void writeTable(ZipOutputStream zip, String name, StringBuilder table) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(table.toString().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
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
        for (String folder : folders()) {
            removeIncomplete(root.resolve(folder), "recording-*.part");
            for (Path wav : samples(folder)) Files.delete(wav);
        }
    }
}
