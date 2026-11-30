package scfido.learnthenwatch.tv;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/** Shared index of the bundled pronunciation clips, keyed by curriculum ID. */
final class PronunciationCatalog {
    private static PronunciationCatalog instance;
    private final JSONObject items;

    private PronunciationCatalog(JSONObject items) {
        this.items = items;
    }

    static synchronized PronunciationCatalog get(Context context) {
        if (instance != null) return instance;
        JSONObject items;
        try (InputStreamReader reader = new InputStreamReader(
                context.getAssets().open("audio/pronunciations.json"), StandardCharsets.UTF_8)) {
            StringBuilder json = new StringBuilder();
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) != -1) json.append(buffer, 0, count);
            items = new JSONObject(json.toString()).getJSONObject("items");
        } catch (IOException | JSONException error) {
            Log.w("PronunciationCatalog", "Offline pronunciation index unavailable", error);
            items = new JSONObject();
        }
        instance = new PronunciationCatalog(items);
        return instance;
    }

    private JSONObject clips(VocabularyCatalog.Item item, PronunciationAccent accent) {
        JSONObject entry = items.optJSONObject(item.id);
        return entry == null ? null : entry.optJSONObject(accent.storedValue);
    }

    String word(VocabularyCatalog.Item item, PronunciationAccent accent) {
        JSONObject clips = clips(item, accent);
        return clips == null ? (accent == PronunciationAccent.BRITISH ? item.audio : null)
                : clips.optString("word", null);
    }

    String sentence(VocabularyCatalog.Item item, PronunciationAccent accent) {
        JSONObject clips = clips(item, accent);
        return !item.naturalExample() || clips == null || clips.isNull("sentence") ? null
                : clips.optString("sentence", null);
    }
}
