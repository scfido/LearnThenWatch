package scfido.learnthenwatch.tv;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** One microphone hold, then one parent decision. Only confirmed groups go to disk. */
final class SpellingRound {
    static final class Group {
        final SpellingPlan prompt;
        LetterRecording.Clip clip;
        LetterSampleStore.Take saved;

        Group(SpellingPlan prompt) { this.prompt = prompt; }
    }

    private final List<Group> groups = new ArrayList<>();
    private final boolean single;
    private int index;
    private boolean reviewing;

    SpellingRound(List<SpellingPlan> prompts) {
        this(prompts, false);
    }

    SpellingRound(List<SpellingPlan> prompts, boolean single) {
        this.single = single;
        for (SpellingPlan prompt : prompts) groups.add(new Group(prompt));
    }

    int size() { return groups.size(); }
    int index() { return index; }
    Group group(int i) { return groups.get(i); }
    Group current() { return group(index); }
    boolean continuous() { return !single && !reviewing && (size() > 1 || current().prompt.type == SpellingPlan.Type.LIGHT); }

    int seconds() {
        SpellingPlan prompt = current().prompt;
        // One second per letter plus time to notice the new cue. Keep a longer window for a retake.
        return continuous() ? groupSeconds(prompt) : prompt.seconds();
    }

    static int groupSeconds(SpellingPlan prompt) { return Math.max(3, prompt.label.length() + 1); }

    int accepted() {
        int count = 0;
        for (Group group : groups) if (group.clip != null) count++;
        return count;
    }

    /** A replacement is staged only if usable. Losing the mic must not overwrite a good take. */
    String capture(LetterRecording.Clip clip) {
        if (!current().prompt.label.equals(clip.label)) throw new IllegalStateException("Unexpected prompt");
        String error = clip.reviewProblem();
        if (error == null && continuous() && clip.size < clip.samples.length - LetterRecording.RATE)
            error = "收音中断，请补录这一组。";
        if (error == null) current().clip = clip;
        return error;
    }

    boolean advance() {
        if (!continuous() || index + 1 == size()) return false;
        index++;
        return true;
    }

    void review() {
        if (!reviewing || current().clip == null) {
            for (int i = 0; i < size(); i++) {
                if (group(i).clip != null) {
                    index = i;
                    break;
                }
            }
        }
        reviewing = true;
    }

    void select(int i) {
        if (!reviewing || i < 0 || i >= size()) throw new IllegalStateException("Invalid review selection");
        index = i;
    }

    void discard() {
        current().clip = null;
        review();
    }

    // Called on the storage executor. The screen locks editing until the result is applied.
    List<Group> save(LetterSampleStore store, LetterSampleStore.Session owner) throws IOException {
        List<Group> written = new ArrayList<>();
        for (Group group : groups) {
            if (group.clip == null) continue;
            try {
                group.saved = store.saveGroup(owner, group.prompt, group.clip);
                written.add(group);
            } catch (IOException error) {
                if (written.isEmpty()) throw error;
                break;
            }
        }
        return written;
    }

    void committed(List<Group> written, LetterSampleStore.Library library) {
        for (Group group : written) library.add(group.saved);
        groups.removeAll(written);
        index = 0;
        if (!groups.isEmpty()) review();
    }
}
