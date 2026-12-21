package incari.features.schematics;

import static org.assertj.core.api.Assertions.assertThat;

import incari.features.schematics.format.BlockSpec;
import incari.features.schematics.format.Schematic;
import incari.features.schematics.format.SchematicException;
import incari.features.schematics.format.SchematicFiles;
import incari.framework.event.ClickListener;
import incari.framework.game.GameKey;
import incari.framework.game.PlayerView;
import incari.framework.testing.FakePlayer;
import incari.framework.testing.TestGame;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The tool: an area picked and saved as a file, and a schematic moved with the mouse. */
class ToolTest {

    private final SchematicsModule module = new SchematicsModule();
    private final TestGame game = new TestGame(module);
    private FakePlayer player = new FakePlayer();

    @BeforeEach
    void join() {
        player = game.join().at(100.5, 64, 200.5);
    }

    private void pick(int button, int x, int y, int z) {
        game.lookingAt = new int[] {x, y, z};
        assertThat(game.toolClick(button)).isTrue();
    }

    /** Stone, dirt and stairs in a 3 x 2 x 1 area, the rest of it air, its corners picked. */
    private void pickBuild() {
        game.blocks.set(10, 70, 5, "minecraft:stone");
        game.blocks.set(12, 71, 5, "minecraft:oak_stairs[facing=north,half=top]");
        module.select.run();
        // The corners in any order.
        pick(ClickListener.LEFT, 12, 70, 5);
        pick(ClickListener.RIGHT, 10, 71, 5);
    }

    private String hud() {
        return String.join("\n", game.drawHud().drawn);
    }

    @Test
    void anAreaIsPickedNamedAndSavedAsAFileThatLoadsAgain() throws SchematicException {
        assertThat(module.saveArea.isVisible()).isFalse();
        pickBuild();
        assertThat(module.isEnabled()).as("the button turns the module on").isTrue();
        assertThat(game.screens).containsExactly("close");
        assertThat(module.saveArea.isVisible()).isTrue();
        assertThat(hud()).contains("3 x 2 x 1", "keyboard:5: save");
        assertThat(game.drawWorld()).contains("box 10,70,5 to 13,72,6 #ff55aaff", "box 12,70,5 to 13,71,6 #ff55ff55");

        game.typed = " My/castle. ";
        game.press(module.toolKey.get());
        game.ticks(2);
        assertThat(game.messages).containsExactly("Schematics: Saved My_castle.litematic. Load it with Choose...");
        assertThat(module.tool()).isEqualTo(SchematicsModule.Tool.NONE);

        byte[] file = game.saved.get("schematics/My_castle.litematic");
        assertThat(file).isNotNull();
        Schematic saved = SchematicFiles.read("x.litematic", file);
        assertThat(saved.name()).isEqualTo("My_castle");
        assertThat(saved.dataVersion()).isEqualTo(5000);
        assertThat(new int[] {saved.sizeX(), saved.sizeY(), saved.sizeZ()}).containsExactly(3, 2, 1);
        assertThat(saved.blockCount()).isEqualTo(2);
        assertThat(saved.palette().get(saved.at(0, 0, 0))).isEqualTo(BlockSpec.parse("minecraft:stone"));
        assertThat(saved.palette().get(saved.at(1, 0, 0))).isEqualTo(BlockSpec.AIR);
        assertThat(saved.palette().get(saved.at(2, 1, 0)))
                .isEqualTo(BlockSpec.parse("minecraft:oak_stairs[facing=north,half=top]"));
    }

    @Test
    void aBigAreaIsReadOverTicksWithManyKindsOfBlock() throws SchematicException {
        for (int i = 0; i < 40; i++) {
            game.blocks.set(i, 64, i % 7, "minecraft:kind_" + i);
        }
        module.select.run();
        pick(ClickListener.LEFT, 0, 64, 0);
        pick(ClickListener.RIGHT, 63, 95, 63);
        module.saveArea.run();
        game.tick();
        assertThat(hud()).contains("Saving: 50%");
        assertThat(game.saved).isEmpty();
        game.tick();
        Schematic saved = SchematicFiles.read("x", game.saved.get("schematics/My build.litematic"));
        assertThat(saved.blockCount()).isEqualTo(40);
        for (int i = 0; i < 40; i++) {
            assertThat(saved.palette().get(saved.at(i, 0, i % 7)).name()).isEqualTo("minecraft:kind_" + i);
        }
    }

    @Test
    void whatCantBeSavedSaysWhy() {
        module.select.run();
        pick(ClickListener.LEFT, 0, 0, 0);
        pick(ClickListener.RIGHT, 200, 200, 200);
        module.saveArea.run();
        assertThat(game.messages)
                .containsExactly("Schematics: 201 x 201 x 201 is too big to save: 4194304 blocks at most.");

        pick(ClickListener.RIGHT, 1, 1, 1);
        module.saveArea.run();
        game.tick();
        assertThat(game.messages).last().isEqualTo("Schematics: There are no blocks between the corners.");

        pickBuild();
        game.canSave = false;
        module.saveArea.run();
        game.tick();
        assertThat(game.messages).last().isEqualTo("Schematics: Couldn't save My build.");
        assertThat(game.saved).isEmpty();

        pickBuild();
        module.saveArea.run();
        game.leave();
        assertThat(game.messages).last().isEqualTo("Schematics: Saving stopped: the area is out of sight.");
        module.select.run();
        assertThat(game.messages).last().isEqualTo("Schematics: Join a world first.");
    }

    @Test
    void clicksAreTheGamesUnlessTheToolIsOut() {
        module.setEnabled(true);
        assertThat(game.toolClick(ClickListener.LEFT)).isFalse();
        game.press(module.toolKey.get());
        game.tick();
        assertThat(module.tool()).isEqualTo(SchematicsModule.Tool.SELECT);
        assertThat(game.toolClick(ClickListener.MIDDLE)).isFalse();
        // Nothing in view: the block the player stands in.
        assertThat(game.toolClick(ClickListener.LEFT)).isTrue();
        assertThat(game.drawWorld()).contains("box 100,64,200 to 101,65,201 #ff55ff55");
        game.press(module.toolKey.get());
        game.tick();
        assertThat(module.tool()).isEqualTo(SchematicsModule.Tool.NONE);
        assertThat(game.toolClick(ClickListener.LEFT)).isFalse();
        assertThat(game.drawWorld()).isEmpty();

        module.select.run();
        module.setEnabled(false);
        assertThat(module.tool()).isEqualTo(SchematicsModule.Tool.NONE);
    }

    @Test
    void aPortalPutsTheToolAway() {
        pickBuild();
        player.in(PlayerView.NETHER);
        game.tick();
        assertThat(module.tool()).isEqualTo(SchematicsModule.Tool.NONE);
        assertThat(module.saveArea.isVisible()).isFalse();
    }

    @Test
    void theMouseMovesAndTurnsTheSchematic() {
        module.setEnabled(true);
        game.chosenName = "tower.schem";
        game.chosenBytes = SchematicsModuleTest.tower();
        module.choose.run();
        game.press(module.toolKey.get());
        game.tick();
        assertThat(module.tool()).isEqualTo(SchematicsModule.Tool.MOVE);
        assertThat(hud()).contains("Right click: push");

        player.facing(90);
        game.toolClick(ClickListener.RIGHT);
        assertThat(game.drawWorld()).contains("box 101,64,200 to 104,66,201 #ff55aaff");
        game.toolClick(ClickListener.LEFT);
        player.looking(80);
        game.toolClick(ClickListener.LEFT);
        assertThat(game.drawWorld()).contains("box 100,65,200 to 103,67,201 #ff55aaff");

        game.keysDown.add(GameKey.SNEAK);
        game.toolClick(ClickListener.RIGHT);
        assertThat(game.drawWorld()).contains("ghost minecraft:oak_stairs[facing=east] at 100,65,202");
        game.toolClick(ClickListener.LEFT);
        assertThat(game.drawWorld()).contains("ghost minecraft:oak_stairs[facing=north] at 102,65,200");

        module.unload.run();
        assertThat(module.tool()).isEqualTo(SchematicsModule.Tool.NONE);
    }

    @Test
    void fileNamesAreSafe() {
        assertThat(AreaReader.fileName("../../etc: \"x\"", "f")).isEqualTo("_._.._etc_ _x_");
        assertThat(AreaReader.fileName(" .. ", "f")).isEqualTo("_");
        assertThat(AreaReader.fileName("  ", "f")).isEqualTo("f");
        assertThat(AreaReader.fileName("Schloß 2 (neu)", "f")).isEqualTo("Schloß 2 (neu)");
        assertThat(AreaReader.fileName("a".repeat(100), "f")).hasSize(64);
    }
}
