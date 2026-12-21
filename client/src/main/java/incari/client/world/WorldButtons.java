package incari.client.world;

import com.mojang.logging.LogUtils;
import incari.client.ui.EditedScreen;
import incari.client.ui.Theme;
import incari.client.ui.Ui;
import incari.framework.lang.Lang;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Updatable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageException;
import net.minecraft.world.level.storage.LevelSummary;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Import World and Export, where the player is already looking at worlds: on the world list, Import
 * World beside Create New World (both add a world) and Export beside Edit (both act on the one
 * selected). With no worlds yet the game skips the list for Create New World, so Import World is
 * there too, or a player bringing their worlds along would never find it. Render thread.
 */
public final class WorldButtons {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The world list's button rows at their widest; narrower screens take what they have. */
    private static final int LIST_ROW_WIDTH = 388;

    /** Create New World's button row, as wide as the game's own two buttons. */
    private static final int CREATE_ROW_WIDTH = 308;

    private WorldButtons() {}

    /** {@code ScreenEdits}, after each layout of the world list: both buttons, in its two rows. */
    public static void editList(EditedScreen<SelectWorldScreen> edited) {
        AbstractWidget create = edited.find("selectWorld.create");
        AbstractWidget edit = edited.find("selectWorld.edit");
        WorldSelectionList list = list(edited);
        if (create == null || edit == null || list == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        int width = Math.min(LIST_ROW_WIDTH, edited.width() - 2 * Theme.GAP);

        List<AbstractWidget> top = buttonsAt(edited, create.getY());
        List<AbstractWidget> bottom = buttonsAt(edited, edit.getY());
        Button importWorld = importButton(
                () -> WorldImportScreen.open(minecraft, new WorldImportScreen(edited.screen(), list::returnToScreen)));
        top.add(edited.add(importWorld));
        bottom.add(bottom.indexOf(edit) + 1, edited.add(new ExportButton(edited.screen(), list)));
        spread(top, edited.width(), width, create.getY());
        spread(bottom, edited.width(), width, edit.getY());
    }

    /** {@code ScreenEdits}, after each layout of Create New World: Import World, if there are no worlds. */
    public static void editCreate(EditedScreen<CreateWorldScreen> edited) {
        AbstractWidget cancel = edited.find("gui.cancel");
        Minecraft minecraft = Minecraft.getInstance();
        if (cancel == null || !noWorlds(minecraft)) {
            return;
        }
        List<AbstractWidget> row = buttonsAt(edited, cancel.getY());
        CreateWorldScreen screen = edited.screen();
        Button importWorld = importButton(() -> WorldImportScreen.open(minecraft, new WorldImportScreen(screen, () -> {
            // Closed as Cancel would, for its temporary files; then the list, which now has a world.
            screen.popScreen();
            minecraft.gui.setScreen(new SelectWorldScreen(new TitleScreen()));
        })));
        importWorld.setTabOrderGroup(cancel.getTabOrderGroup());
        row.add(row.indexOf(cancel), edited.add(importWorld));
        spread(row, edited.width(), CREATE_ROW_WIDTH, cancel.getY());
    }

    private static Button importButton(Runnable action) {
        Button button = Ui.button(Component.literal(Lang.tr("Import World")), Theme.CONTROL_WIDTH, action);
        button.setTooltip(Ui.tooltip(Lang.tr("Add a world from a .zip file.")));
        return button;
    }

    private static boolean noWorlds(Minecraft minecraft) {
        try {
            return minecraft.getLevelSource().findLevelCandidates().isEmpty();
        } catch (LevelStorageException e) {
            LOGGER.warn("Couldn't look for worlds: {}", e.toString());
            return false;
        }
    }

    private static @Nullable WorldSelectionList list(EditedScreen<SelectWorldScreen> edited) {
        for (GuiEventListener child : edited.screen().children()) {
            if (child instanceof WorldSelectionList list) {
                return list;
            }
        }
        return null;
    }

    /** The screen's buttons in the row at {@code y}, in the order the game added them: left to right. */
    private static List<AbstractWidget> buttonsAt(EditedScreen<?> edited, int y) {
        List<AbstractWidget> row = new ArrayList<>();
        for (AbstractWidget widget : edited.widgets()) {
            if (widget instanceof Button && widget.getY() == y) {
                row.add(widget);
            }
        }
        return row;
    }

    /** Lays {@code row} out centred, each as wide as the others, {@code width} in all. */
    private static void spread(List<AbstractWidget> row, int screenWidth, int width, int y) {
        int each = (width - (row.size() - 1) * Theme.GAP) / row.size();
        int x = (screenWidth - (each * row.size() + (row.size() - 1) * Theme.GAP)) / 2;
        for (AbstractWidget widget : row) {
            widget.setWidth(each);
            widget.setPosition(x, y);
            x += each + Theme.GAP;
        }
    }

    /** Exports the selected world; off while none is, or while it's open somewhere else. */
    private static final class ExportButton extends Button.Plain implements Updatable {

        private final WorldSelectionList list;

        ExportButton(SelectWorldScreen screen, WorldSelectionList list) {
            super(
                    0,
                    0,
                    Theme.SMALL_BUTTON_WIDTH,
                    Theme.CONTROL_HEIGHT,
                    Component.literal(Lang.tr("Export")),
                    button -> {
                        LevelSummary world = selected(list);
                        if (world != null) {
                            WorldExport.export(Minecraft.getInstance(), screen, world);
                        }
                    },
                    DEFAULT_NARRATION);
            this.list = list;
            this.active = selected(list) != null;
            setTooltip(Ui.tooltip(Lang.tr("Save this world as a .zip file, to keep, share or import elsewhere.")));
        }

        @Override
        public void update(DeltaTracker deltaTracker) {
            this.active = selected(list) != null;
        }

        /** The selected world if it can be exported, one too broken or new to play included. */
        private static @Nullable LevelSummary selected(WorldSelectionList list) {
            return list.getSelectedOpt()
                    .map(WorldSelectionList.WorldListEntry::getLevelSummary)
                    .filter(world -> !world.isLocked() && !(world instanceof LevelSummary.SymlinkLevelSummary))
                    .orElse(null);
        }
    }
}
