package scfido.learnthenwatch.tv;

/** The accent used for offline words and example sentences. */
public enum PronunciationAccent {
    BRITISH("en-gb", "英式"),
    AMERICAN("en-us", "美式");

    final String storedValue, label;

    PronunciationAccent(String storedValue, String label) {
        this.storedValue = storedValue;
        this.label = label;
    }

    static PronunciationAccent fromStored(String value) {
        return AMERICAN.storedValue.equals(value) ? AMERICAN : BRITISH;
    }

    PronunciationAccent next() {
        return this == BRITISH ? AMERICAN : BRITISH;
    }
}
