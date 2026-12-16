package scfido.learnthenwatch.tv;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    /** Only handles obtained from this store can be played, replaced or deleted. */
    static final class Take {
        private final Path path;
        final String label;
        final int speaker, index;
        final SpellingPlan.Type type;
        final long modified, bytes;

        private Take(Path path, String folder) throws IOException {
            Entry entry = new Entry(path, folder);
            this.path = path;
            label = entry.label;
            speaker = entry.speaker.equals("unknown") ? 0 : Integer.parseInt(entry.speaker.substring(1));
            type = TRAINING.equals(folder) ? SpellingPlan.Type.valueOf(entry.type) : null;
            index = type == null ? ALPHABET.indexOf(label) : entry.number - 1;
            modified = Files.getLastModifiedTime(path).toMillis();
            bytes = Files.size(path);
        }

        String duration() {
            return String.format(Locale.ROOT, "%.1f 秒", Math.max(0, bytes - 44) / (2.0 * SAMPLE_RATE));
        }
    }

    /** Metadata only. PCM is loaded on demand for the selected take. Speaker 0 is legacy audio. */
    static final class Library {
        final SpellingPlan.Progress progress = new SpellingPlan.Progress();
        private final Map<String, List<Take>> slots = new HashMap<>();
        private int size;

        private static String key(int speaker, SpellingPlan.Type type, int index) {
            return speaker + "/" + type + "/" + index;
        }

        List<Take> takes(int speaker, SpellingPlan.Type type, int index) {
            return slots.getOrDefault(key(speaker, type, index), Collections.emptyList());
        }

        int size() { return size; }

        void add(Take take) {
            List<Take> slot = slots.computeIfAbsent(key(take.speaker, take.type, take.index), k -> new ArrayList<>());
            int pos = 0;
            while (pos < slot.size() && slot.get(pos).modified > take.modified) pos++;
            slot.add(pos, take);
            if (take.type != null) progress.add(take.speaker, take.type, take.index);
            size++;
        }

        int startLetter(int speaker) {
            int best = 0;
            for (int i = 1; i < ALPHABET.length(); i++)
                if (takes(speaker, null, i).size() < takes(speaker, null, best).size()) best = i;
            return best;
        }
    }

    Library library() throws IOException {
        Library library = new Library();
        for (String folder : folders()) {
            removeIncomplete(root.resolve(folder), "recording-*.part");
            for (Path path : samples(folder)) library.add(new Take(path, folder));
        }
        return library;
    }

    Take saveQuick(Session owner, char letter, LetterRecording.Clip clip) throws IOException {
        if (!String.valueOf(letter).equals(clip.label)) throw new IOException("Unexpected letter");
        return new Take(save(owner, letter, clip.samples, clip.size), clip.label);
    }

    Take saveGroup(Session owner, SpellingPlan prompt, LetterRecording.Clip clip) throws IOException {
        if (!prompt.label.equals(clip.label)) throw new IOException("Unexpected prompt");
        return new Take(save(owner, prompt, clip.samples, clip.size), TRAINING);
    }

    private Path checked(Take take) throws IOException {
        Path file = take.path;
        if (!root.resolve(take.type == null ? take.label : TRAINING).equals(file.getParent())
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.size(file) != take.bytes || Files.getLastModifiedTime(file).toMillis() != take.modified)
            throw new IOException("Recording changed or unavailable");
        return file;
    }

    void delete(Take take) throws IOException { Files.delete(checked(take)); }

    void replace(Session owner, Take take, LetterRecording.Clip clip) throws IOException {
        if (take.speaker != owner.speaker || !take.label.equals(clip.label) || clip.reviewProblem() != null)
            throw new IOException("Invalid replacement");
        writeTake(checked(take), clip.samples, clip.size, true);
    }

    LetterRecording.Clip read(Take take) throws IOException {
        Path path = checked(take);
        // App-generated files have a fixed 44-byte header. Bound the read before allocating PCM.
        if (take.bytes <= 44 || take.bytes > 44 + SAMPLE_RATE * 2 * 20 || take.bytes % 2 != 0)
            throw new IOException("Invalid WAV length");
        ByteBuffer wav = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
        if (wav.limit() != take.bytes || wav.getInt(0) != 0x46464952 || wav.getInt(4) != take.bytes - 8
                || wav.getInt(8) != 0x45564157 || wav.getInt(12) != 0x20746d66 || wav.getInt(16) != 16
                || wav.getShort(20) != 1 || wav.getShort(22) != 1 || wav.getInt(24) != SAMPLE_RATE
                || wav.getShort(34) != 16 || wav.getInt(36) != 0x61746164 || wav.getInt(40) != take.bytes - 44)
            throw new IOException("Invalid WAV format");
        int count = (wav.limit() - 44) / 2;
        LetterRecording.Clip clip = new LetterRecording.Clip(take.label, (count + SAMPLE_RATE - 1) / SAMPLE_RATE);
        wav.position(44);
        wav.asShortBuffer().get(clip.samples, 0, count);
        clip.size = count;
        return clip;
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
