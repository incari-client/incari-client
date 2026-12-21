package incari.client.world;

import com.mojang.blaze3d.Blaze3D;
import com.mojang.logging.LogUtils;
import incari.client.platform.ClientPlatform;
import incari.client.ui.ControlList;
import incari.client.ui.ListScreen;
import incari.client.ui.Theme;
import incari.client.ui.Ui;
import incari.framework.lang.Lang;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

/**
 * Import World: takes a world's zip from the browser's file picker (which opens with the screen), or
 * a zip or folder dropped on the window, and goes on to the world list once it's in. Where the
 * platform shows folders there's no picker: the saves folder opens instead, as players know it.
 */
public final class WorldImportScreen extends ListScreen {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final Runnable imported;
    private Component caption = hint();
    private boolean importing;

    /** @param imported shows the world list, with the new world; run once one is in */
    public WorldImportScreen(Screen parent, Runnable imported) {
        super(Component.literal(Lang.tr("Import World")), parent);
        this.imported = imported;
    }

    /**
     * Shows {@code screen}, and in a page the file picker over it at once. The files picked reach
     * the screen shown as a drop, so it has to be up first.
     */
    static void open(Minecraft minecraft, WorldImportScreen screen) {
        minecraft.gui.setScreen(screen);
        if (!ClientPlatform.get().shell().showsFolders()) {
            screen.choose();
        }
    }

    private static Component hint() {
        return Component.literal(Lang.tr("Choose a world's .zip, or drop it here."));
    }

    private void choose() {
        Path saves = this.minecraft.getLevelSource().getBaseDir();
        try {
            Files.createDirectories(saves);
        } catch (IOException e) {
            LOGGER.warn("Couldn't make {}: {}", saves, e.toString());
        }
        Blaze3D.openFolderToAddFiles(saves);
    }

    @Override
    public void onFilesDrop(List<Path> files) {
        if (importing) {
            return;
        }
        importing = true;
        caption = Component.literal(Lang.tr("Importing..."));
        rebuildWidgets();
        WorldImport.importAll(this.minecraft, files, result -> {
            importing = false;
            if (!result.worlds().isEmpty()) {
                WorldImport.toast(this.minecraft, result);
                if (Objects.equals(this.minecraft.gui.screen(), this)) {
                    imported.run();
                }
                return;
            }
            caption = Component.literal(Lang.tr("Couldn't find a world in that file."))
                    .withColor(Theme.WARNING);
            if (Objects.equals(this.minecraft.gui.screen(), this)) {
                rebuildWidgets();
            }
        });
    }

    @Override
    protected Component caption() {
        return caption;
    }

    @Override
    protected List<ControlList.Row> rows(ControlList list) {
        return List.of(
                line(list, Lang.tr("Any Java Edition world works, zipped.")),
                line(list, Lang.tr("It's added as a new world.")),
                line(list, Lang.tr("Your other worlds don't change.")));
    }

    private static ControlList.Row line(ControlList list, String text) {
        return list.heading(Component.literal(text).withColor(Theme.MUTED));
    }

    @Override
    protected void footer(LinearLayout footer) {
        boolean folders = ClientPlatform.get().shell().showsFolders();
        Button choose = footer.addChild(Ui.button(
                Component.literal(folders ? Lang.tr("Open Saves Folder") : Lang.tr("Choose File")),
                Theme.FOOTER_BUTTON_WIDTH,
                this::choose));
        Button cancel =
                footer.addChild(Ui.button(CommonComponents.GUI_CANCEL, Theme.FOOTER_BUTTON_WIDTH, this::onClose));
        choose.active = !importing;
        cancel.active = !importing;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return !importing;
    }
}
