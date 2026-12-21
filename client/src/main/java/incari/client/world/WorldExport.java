package incari.client.world;

import com.mojang.logging.LogUtils;
import incari.client.platform.ClientPlatform;
import incari.framework.lang.Lang;
import incari.platform.api.PlatformShell;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.GenericWaitingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FileUtil;
import net.minecraft.util.Util;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;
import net.minecraft.world.level.validation.ContentValidationException;
import org.slf4j.Logger;

/**
 * Export on the world list: the selected world as a zip named after it, which {@link WorldImport}
 * (or any Java Edition player's saves folder) takes back. A page downloads it; a platform that
 * shows folders writes it to {@code exports/} and opens that.
 */
final class WorldExport {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String FOLDER = "exports";
    private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId();

    private WorldExport() {}

    /**
     * Zips the world on the background pool behind a waiting screen, then shows {@code back} again.
     * The world stays locked meanwhile, so nothing plays or deletes it half-read.
     */
    static void export(Minecraft minecraft, Screen back, LevelSummary world) {
        LevelStorageSource.LevelStorageAccess access;
        try {
            access = minecraft.getLevelSource().validateAndCreateAccess(world.getLevelId());
        } catch (IOException | ContentValidationException e) {
            LOGGER.warn("Couldn't open {} to export it", world.getLevelId(), e);
            SystemToast.onWorldAccessFailure(minecraft, world.getLevelId());
            return;
        }
        String name = world.getLevelName();
        minecraft.gui.setScreen(GenericWaitingScreen.createWaitingWithoutButton(
                Component.literal(Lang.tr("Exporting World")), Component.literal(name)));
        Path exports = minecraft.gameDirectory.toPath().resolve(FOLDER);
        var _ = CompletableFuture.runAsync(
                        () -> {
                            try {
                                write(access.getLevelPath(LevelResource.ROOT), world.getLevelId(), name, exports);
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        },
                        Util.backgroundExecutor())
                .whenCompleteAsync(
                        (_, failure) -> {
                            access.safeClose();
                            if (failure != null) {
                                LOGGER.warn("Couldn't export {}", world.getLevelId(), failure);
                            }
                            minecraft.gui.setScreen(back);
                            String title =
                                    failure == null ? Lang.tr("World exported") : Lang.tr("Couldn't export the world");
                            SystemToast.addOrUpdate(
                                    minecraft.gui.toastManager(),
                                    TOAST,
                                    Component.literal(title),
                                    Component.literal(name));
                        },
                        minecraft);
    }

    private static void write(Path world, String id, String name, Path exports) throws IOException {
        PlatformShell shell = ClientPlatform.get().shell();
        // normalize: the level's root is "<world>/.", whose files would be named through the dot.
        Path folder = world.toAbsolutePath().normalize();
        if (!shell.showsFolders()) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            FolderDownloads.zip(folder, id, bytes);
            shell.download(fileName(name, id) + ".zip", bytes.toByteArray());
            return;
        }
        writeFile(folder, id, name, exports);
        shell.openPath(exports.toAbsolutePath().toString());
    }

    /** Writes the world into {@code exports} under a name of its own; a half-written zip is removed. */
    static Path writeFile(Path folder, String id, String name, Path exports) throws IOException {
        Files.createDirectories(exports);
        Path file = exports.resolve(FileUtil.findAvailableName(exports, fileName(name, id), ".zip"));
        boolean whole = false;
        try (OutputStream out = Files.newOutputStream(file)) {
            FolderDownloads.zip(folder, id, out);
            whole = true;
        } finally {
            if (!whole) {
                Files.deleteIfExists(file);
            }
        }
        return file;
    }

    /** The world's name as players know it, safe as a file's; its folder's if it has none. */
    static String fileName(String name, String id) {
        String safe = FileUtil.sanitizeName(name).strip();
        return safe.isEmpty() ? id : safe;
    }
}
