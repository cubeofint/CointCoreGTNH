package coint.restart;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import net.minecraft.server.MinecraftServer;

import serverutils.lib.data.Universe;
import serverutils.task.backup.BackupTask;

/** Runs a named restart backup using the ServerUtilities API installed on the server. */
abstract class ServerUtilitiesBackup {

    interface Job {

        /** Returns the finished archive, or null while the backup is in progress. */
        File poll();
    }

    abstract boolean isBusy() throws ReflectiveOperationException;

    /** A null job means the backup subsystem was busy and the caller can retry. */
    abstract Job start(MinecraftServer server, String name) throws IOException, ReflectiveOperationException;

    static ServerUtilitiesBackup detect() throws ReflectiveOperationException {
        ClassLoader loader = BackupTask.class.getClassLoader();
        Class<?> coordinator;
        try {
            coordinator = Class.forName("serverutils.task.backup.BackupCoordinator", false, loader);
        } catch (ClassNotFoundException absent) {
            return new Legacy();
        }
        return new Coordinated(coordinator, loader);
    }

    // Keep legacy-only field and constructor references out of the coordinator path.
    private static final class Legacy extends ServerUtilitiesBackup {

        @Override
        boolean isBusy() {
            return BackupTask.thread != null;
        }

        @Override
        Job start(MinecraftServer server, String name) throws IOException {
            File archive = new File(BackupTask.BACKUP_FOLDER, name + ".zip");
            if (archive.exists()) {
                throw new IOException("Restart backup already exists: " + archive);
            }
            new BackupTask(server, name).execute(Universe.get());
            return () -> isBusy() ? null : archive;
        }
    }

    // The coordinator API is present in newer packs and is absent from our compile-time ServerUtilities.
    private static final class Coordinated extends ServerUtilitiesBackup {

        private final Method isRunning;
        private final Method fromConfig;
        private final Field customName;
        private final Field incremental;
        private final Constructor<?> createRoutine;
        private final Method startBackup;
        private final Field savedResult;
        private final Field destination;
        private final Field error;

        Coordinated(Class<?> coordinator, ClassLoader loader) throws ReflectiveOperationException {
            String prefix = "serverutils.task.backup.";
            Class<?> routine = Class.forName(prefix + "BackupRoutine", false, loader);
            Class<?> options = Class.forName(prefix + "BackupRoutine$Options", false, loader);
            Class<?> result = Class.forName(prefix + "BackupResult", false, loader);

            isRunning = coordinator.getMethod("isRunning");
            fromConfig = options.getMethod("fromConfig");
            customName = options.getField("customName");
            incremental = options.getField("incremental");
            createRoutine = routine.getConstructor(Universe.class, options);
            startBackup = coordinator.getMethod("startBackup", routine, Consumer.class);
            savedResult = result.getField("save");
            destination = savedResult.getType()
                .getField("destination");
            error = savedResult.getType()
                .getField("error");
        }

        @Override
        boolean isBusy() throws ReflectiveOperationException {
            return (Boolean) isRunning.invoke(null);
        }

        @Override
        Job start(MinecraftServer server, String name) throws ReflectiveOperationException {
            Object options = fromConfig.invoke(null);
            customName.set(options, name);
            incremental.setBoolean(options, false);
            Object routine = createRoutine.newInstance(Universe.get(), options);

            CompletableFuture<File> archive = new CompletableFuture<>();
            Consumer<Object> completed = result -> {
                try {
                    Object saved = savedResult.get(result);
                    Throwable failure = (Throwable) error.get(saved);
                    if (failure != null) {
                        archive.completeExceptionally(failure);
                        return;
                    }
                    File file = (File) destination.get(saved);
                    if (file == null) {
                        throw new IOException("ServerUtilities did not report a restart backup archive");
                    }
                    archive.complete(file);
                } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError failure) {
                    archive.completeExceptionally(failure);
                }
            };

            if (!(Boolean) startBackup.invoke(null, routine, completed)) {
                return null;
            }
            return () -> archive.getNow(null);
        }
    }
}
