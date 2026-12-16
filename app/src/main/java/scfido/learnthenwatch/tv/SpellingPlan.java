package scfido.learnthenwatch.tv;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static scfido.learnthenwatch.tv.LetterSampleStore.ALPHABET;

/** Stable, zero-based prompt numbers within each exercise. A gap is an unfinished prompt. */
final class SpellingPlan {
    enum Type {
        LIGHT("轻量连读", 30),
        SINGLE("单字母乱序", 260),
        PAIR("随机 2 个字母", 100),
        TRIPLE("随机 3 个字母", 150),
        SHORT("随机 4–6 个字母", 150),
        LONG("随机 7–10 个字母", 50),
        REPEAT("连续重复字母", 100),
        SIMILAR("易混淆字母", 100),
        WORD("单词逐字母拼读", 100),
        NOISE("环境声 · 不读字母", 50);

        final String title;
        final int target;

        Type(String title, int target) {
            this.title = title;
            this.target = target;
        }
    }

    // Each of the first two holds covers A–Z once. Keep these groups and their numbering stable.
    static final int GROUPS = 5;
    private static final String[] LIGHT_LABELS = (
            "AHKMR BNXYQ CGWJT DUZLF EPIVOS " +
            "TPCVY IWDFG JLBAZ KENUS XROQMH " +
            "AAB PPLL MNN TEEB ROOKK " +
            "BPDT MNMN CGJV AJKY UQW " +
            "CAT BOOK FISH APPLE RED " +
            "HELLO DOG GREEN MILK BALL").split(" ");
    private static final String[] WORDS = (
            "APPLE BOOK HELLO BALL DOOR SCHOOL TREE GREEN HAPPY LITTLE " +
            "CAT DOG FISH BIRD HORSE DUCK RABBIT TIGER MONKEY ELEPHANT " +
            "RED BLUE BLACK WHITE YELLOW PINK ORANGE BROWN PURPLE GREY " +
            "ONE TWO THREE FOUR FIVE SIX SEVEN EIGHT NINE TEN " +
            "PEN BAG DESK CHAIR PENCIL PAPER RULER WINDOW CLOCK TEACHER " +
            "SUN MOON STAR SKY RAIN WIND CLOUD SNOW FLOWER RIVER " +
            "MILK EGG WATER BREAD CAKE BANANA CHEESE DINNER RICE JUICE " +
            "CAR BUS TRAIN BIKE SHIP PLANE ROAD ZOO PARK HOME " +
            "HAND HEAD EYE NOSE MOUTH FOOT EAR FACE HAIR BODY " +
            "BOX QUEEN JUMP VERY KITE WATCH FAMILY FRIEND MORNING COMPUTER").split(" ");
    private static final String[] SIMILAR = {"BPDTV", "CGZE", "MN", "AJK", "IY", "UQW", "FSX", "GJ", "LR", "PV"};
    private static final String[] NOISE = {"保持安静", "轻敲桌面", "轻咳一次", "轻揉纸张", "录周围环境声"};

    final Type type;
    final int number;
    final String label;

    SpellingPlan(Type type, int number) {
        this(type, number, generate(type, number));
    }

    SpellingPlan(Type type, int number, String label) {
        if (number < 0) throw new IllegalArgumentException("Negative prompt number");
        this.type = type;
        this.number = number;
        this.label = label;
    }

    String display() {
        if (type == Type.NOISE) return NOISE[number % NOISE.length];
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < label.length(); i++) {
            if (i > 0) result.append(' ');
            result.append(label.charAt(i));
        }
        return result.toString();
    }

    int seconds() {
        return type == Type.NOISE ? 4 : 2 + (3 * label.length() + 1) / 2;
    }

    private static String generate(Type type, int number) {
        if (number < 0) throw new IllegalArgumentException("Negative prompt number");
        // Do not depend on the order in which the family opens or skips exercises.
        Random random = new Random(31L * type.name().hashCode() + 1000003L * number);
        switch (type) {
            case LIGHT: return LIGHT_LABELS[number % LIGHT_LABELS.length];
            case SINGLE:
                return shuffled(ALPHABET, number);
            case PAIR: return letters(ALPHABET, 2, random);
            case TRIPLE: return letters(ALPHABET, 3, random);
            case SHORT: return letters(ALPHABET, 4 + number % 3, random);
            case LONG: return letters(ALPHABET, 7 + number % 4, random);
            case REPEAT:
                String letter = shuffled(ALPHABET, number);
                String pair = letter + letter;
                switch (number / 26 % 4) {
                    case 0: return pair;
                    case 1: return pair + letter;
                    case 2: return letters(ALPHABET, 1, random) + pair;
                    default: return letters(ALPHABET, 1, random) + pair + letters(ALPHABET, 1, random);
                }
            case SIMILAR: return letters(SIMILAR[number % SIMILAR.length], 2 + random.nextInt(3), random);
            case WORD: return WORDS[number % WORDS.length];
            case NOISE: return "";
            default: throw new AssertionError(type);
        }
    }

    private static String shuffled(String alphabet, int number) {
        char[] order = alphabet.toCharArray();
        Random random = new Random(9209L + number / order.length);
        for (int i = order.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            char swap = order[j];
            order[j] = order[i];
            order[i] = swap;
        }
        return String.valueOf(order[number % order.length]);
    }

    private static String letters(String alphabet, int length, Random random) {
        StringBuilder result = new StringBuilder();
        while (result.length() < length) {
            char next = alphabet.charAt(random.nextInt(alphabet.length()));
            if (result.length() == 0 || result.charAt(result.length() - 1) != next) result.append(next);
        }
        return result.toString();
    }

    /** Rebuilt from committed WAVs. Skipping only moves the cursor, never the saved count. */
    static final class Progress {
        private final Map<Integer, EnumMap<Type, BitSet>> completed = new HashMap<>();
        private int total;

        private BitSet saved(int speaker, Type type) {
            return completed.computeIfAbsent(speaker, id -> new EnumMap<>(Type.class))
                    .computeIfAbsent(type, key -> new BitSet());
        }

        void add(int speaker, Type type, int number) {
            BitSet done = saved(speaker, type);
            if (!done.get(number)) {
                done.set(number);
                total++;
            }
        }

        // A deletion in an earlier cycle must not hide later recordings.
        int limit(int speaker, Type type) {
            BitSet done = saved(speaker, type);
            int slots = Math.max(done.length(), done.nextClearBit(0) + 1);
            return ((slots + type.target - 1) / type.target) * type.target;
        }

        int total() { return total; }
        int count(int speaker, Type type) { return saved(speaker, type).cardinality(); }

        SpellingPlan first(int speaker, Type type) {
            return new SpellingPlan(type, saved(speaker, type).nextClearBit(0));
        }

        List<SpellingPlan> groups(int speaker, SpellingPlan first, boolean continuous) {
            List<SpellingPlan> prompts = new ArrayList<>();
            prompts.add(first);
            boolean light = first.type == Type.LIGHT;
            if (!light && !continuous) return prompts;
            // A missed light prompt gets its own catch-up run, without borrowing from the next five.
            int span = light ? GROUPS : first.type.target;
            int end = (first.number / span + 1) * span;
            BitSet done = saved(speaker, first.type);
            for (int n = done.nextClearBit(first.number + 1); n < end && prompts.size() < GROUPS; n = done.nextClearBit(n + 1))
                prompts.add(new SpellingPlan(first.type, n));
            return prompts;
        }

        SpellingPlan next(int speaker, SpellingPlan current) {
            BitSet done = saved(speaker, current.type);
            int target = current.type.target;
            int start = current.number / target * target;
            int next = done.nextClearBit(current.number + 1);
            if (next >= start + target) next = done.nextClearBit(start);
            return new SpellingPlan(current.type, next);
        }
    }
}
