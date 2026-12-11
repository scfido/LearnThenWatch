package scfido.learnthenwatch.tv;

import android.app.Application;
import android.util.Log;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/** Recover an interrupted fade before any activity, service, receiver or boot recovery runs. */
public final class LearnThenWatchApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        PlaybackVolumeFade.recover(this);
        removeRetiredSpeechModels();
    }

    private void removeRetiredSpeechModels() {
        Path root = getNoBackupFilesDir().toPath();
        String[] retired = {"vosk-model-small-en-us-0.15", "vosk-model-en-us-0.22-lgraph"};
        for (String model : retired) {
            for (String suffix : new String[]{"", ".tmp"}) {
                Path dir = root.resolve(model + suffix);
                if (Files.exists(dir)) new Thread(() -> removeModelDirectory(dir), "retired-model-cleanup").start();
            }
        }
    }

    private static void removeModelDirectory(Path directory) {
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                    if (failure != null) throw failure;
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException error) {
            Log.w("LearnThenWatch", "Could not finish removing a retired speech model", error);
        }
    }
}
