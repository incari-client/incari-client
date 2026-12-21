package incari.features.schematics;

import incari.features.schematics.format.BlockSpec;
import incari.features.schematics.format.LitematicWriter;
import incari.features.schematics.format.Schematic;
import incari.features.schematics.format.SchematicException;
import incari.features.schematics.format.SchematicFiles;
import incari.framework.Category;
import incari.framework.Module;
import incari.framework.event.ClickListener;
import incari.framework.event.Events;
import incari.framework.game.Blocks;
import incari.framework.game.Game;
import incari.framework.game.GameKey;
import incari.framework.game.Mirror;
import incari.framework.game.PlayerView;
import incari.framework.hud.BlockGhosts;
import incari.framework.hud.WorldCanvas;
import incari.framework.lang.Lang;
import incari.framework.setting.ActionSetting;
import incari.framework.setting.BooleanSetting;
import incari.framework.setting.ChoiceSetting;
import incari.framework.setting.ColorSetting;
import incari.framework.setting.IntSetting;
import incari.framework.setting.Key;
import incari.framework.setting.KeySetting;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Schematics (ADR 0066): a structure from a file, placed in the world as see-through blocks to
 * build by. It's moved, turned and mirrored where it stands; what's still missing shows as ghosts,
 * the wrong blocks as boxes, and a list says what's left to place. Reads {@code .litematic}, Sponge
 * {@code .schem} and the game's structure {@code .nbt}. One schematic at a time, kept until another
 * is chosen or it's unloaded, whatever world the player goes to; drawn and checked only in the
 * dimension it was placed in.
 *
 * <p>Its tool takes the mouse while it's out ({@link Tool}): to pick an area's two corners and save
 * the blocks between as a {@code .litematic}, or to push and turn the schematic into place.
 */
public final class SchematicsModule extends Module {

    /** Where in the game directory the files are. */
    static final String FOLDER = "schematics";

    /** At most this many boxes a frame, nearest sections first: thousands would slow a Chromebook. */
    static final int MAX_BOXES = 1024;

    /** Ticks between the material list's counts. */
    static final int MATERIAL_TICKS = 10;

    /** How far the tool picks a block, well past the player's reach: a big build's far corner. */
    static final int TOOL_RANGE = 96;

    /** Looking this far up or down, degrees, the tool moves the schematic up or down. */
    private static final float STEEP = 45;

    /** The first corner's box, the second's, and the box of the block a click would pick. */
    private static final int FIRST_COLOR = 0xFF55FF55;

    private static final int SECOND_COLOR = 0xFFFFAA00;
    private static final int AIM_COLOR = 0xFFFFFFFF;

    /** B, as the game numbers keys: neither the game nor another module uses it. */
    private static final int KEY_B = 5;

    /** What the mouse's buttons do. */
    enum Tool {
        /** What the game has them do. */
        NONE,
        /** Pick the two corners of an area to save. */
        SELECT,
        /** Move and turn the schematic. */
        MOVE
    }

    /** What's shown as ghosts. */
    enum Ghosts {
        MISSING("Missing blocks"),
        ALL("Every block"),
        NONE("None");

        private final String label;

        Ghosts(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    /** Which of the schematic's layers are drawn. */
    enum Layers {
        ALL("All"),
        BELOW("Up to a layer"),
        ONE("One layer");

        private final String label;

        Layers(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    final ActionSetting choose = settings()
            .action("choose", "Schematic", "Choose...", this::chooseFile)
            .describedAs("Picks a schematic file to build: .litematic, .schem or .nbt.");
    final ActionSetting select = settings()
            .action("select", "Save a build", "Select area", this::startSelecting)
            .describedAs("Pick two corners in the world, then save what's between them as a .litematic file.");
    final ActionSetting saveArea = settings()
            .action("save-area", "Selected area", "Save...", this::askToSave)
            .describedAs("Saves the blocks between the two corners as a file.")
            .visibleWhen(this::hasArea);
    final ActionSetting move = settings()
            .action("move", "Move and turn", "Start", this::startMoving)
            .describedAs(
                    "Right click pushes it the way you look, left click pulls it back; sneak and click to turn it.")
            .visibleWhen(this::isLoaded);
    final ActionSetting stopTool = settings()
            .action("stop-tool", "Schematic tool", "Put away", this::putAway)
            .describedAs("Gives the mouse buttons back to the game.")
            .visibleWhen(() -> tool() != Tool.NONE);
    final ActionSetting here = settings()
            .action("here", "Place", "Here", this::moveHere)
            .describedAs("Moves the schematic's corner to where you stand.")
            .visibleWhen(this::isLoaded);
    final ActionSetting turn = settings()
            .action("turn", "Turn", "90° right", () -> turn(1))
            .describedAs("Turns it a quarter clockwise where it stands.")
            .visibleWhen(this::isLoaded);
    final ActionSetting mirror = settings()
            .action("mirror", "Mirror", "Next", this::nextMirror)
            .describedAs("Mirrors it east-west, then north-south, then not.")
            .visibleWhen(this::isLoaded);
    final ActionSetting unload = settings()
            .action("unload", "Unload", "Unload", this::unloadSchematic)
            .describedAs("Takes the schematic out of the world.")
            .visibleWhen(this::isLoaded);
    final ChoiceSetting<Ghosts> ghosts = settings()
            .choice("ghosts", "Ghosts", Ghosts.values(), Ghosts.MISSING, Ghosts::label)
            .describedAs("Which of the schematic's blocks show as see-through ghosts.");
    final IntSetting opacity = settings()
            .integer("opacity", "Ghost opacity", 10, 90, 45)
            .formattedAs(value -> value + "%")
            .describedAs("How solid the ghosts are.");
    final IntSetting range = settings()
            .integer("range", "Range", 16, 128, 48)
            .formattedAs(value -> Lang.format("%s blocks", value))
            .describedAs("How far from you ghosts and boxes show; nearer is faster.");
    final ChoiceSetting<Layers> layers = settings()
            .choice("layers", "Layers", Layers.values(), Layers.ALL, Layers::label)
            .describedAs("Shows the whole schematic, or one layer to build by.");
    final BooleanSetting outline =
            settings().bool("outline", "Show its box", true).describedAs("Outlines the schematic's whole box.");
    final ColorSetting outlineColor = settings()
            .color("outline-color", "Box color", 0x55AAFF)
            .describedAs("The outline's color.")
            .visibleWhen(outline::get);
    final BooleanSetting highlight = settings()
            .bool("highlight", "Mark wrong blocks", true)
            .describedAs("Boxes blocks that differ from the schematic.");
    final ColorSetting wrongColor = settings()
            .color("wrong-color", "Wrong block", 0xFF3333)
            .describedAs("A different block from the schematic's.")
            .visibleWhen(highlight::get);
    final ColorSetting stateColor = settings()
            .color("state-color", "Wrong way", 0xFFAA00)
            .describedAs("The right block, but facing or set another way.")
            .visibleWhen(highlight::get);
    final ColorSetting extraColor = settings()
            .color("extra-color", "Extra block", 0xFF55FF)
            .describedAs("A block where the schematic has air.")
            .visibleWhen(highlight::get);
    final KeySetting toolKey = settings()
            .key("tool-key", "Tool key", Key.keyboard(KEY_B))
            .describedAs("Moves the loaded schematic, or selects an area to save. Sneak to always select.")
            .onPress(this::toolKeyPressed);
    final KeySetting hereKey = settings()
            .key("here-key", "Place here key", Key.NONE)
            .describedAs("Moves the schematic's corner to where you stand.")
            .onPress(this::moveHere);
    final KeySetting turnKey = settings()
            .key("turn-key", "Turn key", Key.NONE)
            .describedAs("Turns it a quarter clockwise; anticlockwise while sneaking.")
            .onPress(() -> turn(sneaking() ? -1 : 1));
    final KeySetting mirrorKey = settings()
            .key("mirror-key", "Mirror key", Key.NONE)
            .describedAs("Mirrors it east-west, then north-south, then not.")
            .onPress(this::nextMirror);
    final KeySetting nudgeKey = settings()
            .key("nudge-key", "Nudge key", Key.NONE)
            .describedAs("Moves it a block the way you face; back while sneaking.")
            .onPress(this::nudge);
    final KeySetting raiseKey = settings()
            .key("raise-key", "Up key", Key.NONE)
            .describedAs("Moves it a block up; down while sneaking.")
            .onPress(() -> raise(sneaking() ? -1 : 1));
    final KeySetting layerKey = settings()
            .key("layer-key", "Layer key", Key.NONE)
            .describedAs("Shows the next layer up; down while sneaking.")
            .onPress(() -> moveLayer(sneaking() ? -1 : 1));

    private @Nullable Loaded loaded;

    private Tool tool = Tool.NONE;
    private final Selection selection = new Selection();

    /** The area being read to save, a part a tick. */
    private @Nullable AreaReader reader;

    /** The dimension {@link #selection} and {@link #reader} are in. */
    private @Nullable String toolDimension;

    /** The block a click would pick, as of the last tick; meaningful while selecting. */
    private final int[] aim = new int[3];

    /** Whether {@link #aim} has been worked out since the tool came out. */
    private boolean aimed;

    /** The layer drawn, in world y, while {@link #layers} isn't All. */
    private int layer;

    /** Goes up whenever what the ghosts show might have changed everywhere. */
    private long ghostRevision = 1;

    private final GhostView ghostView = new GhostView();
    private long ticks;

    /** The player's dimension at the last tick; null outside a world. */
    private @Nullable String dimension;

    /**
     * Whether the player is in the schematic's dimension, as of the last tick: it's drawn and
     * checked only there. A field, as the ghosts ask block by block.
     */
    private boolean inDimension = true;

    private final StatusPanel status = new StatusPanel(this);
    private final MaterialPanel materials = new MaterialPanel(this);
    private final ToolPanel toolPanel = new ToolPanel(this);

    /** A schematic loaded and placed: what's worked out from it once, and again as it moves. */
    static final class Loaded {

        final Schematic schematic;
        final Placement placement;

        /** The game's state for each palette index, as the file has it; UNKNOWN where the game has none. */
        final int[] baseStates;

        /** {@link #baseStates} mirrored and turned as placed. */
        final int[] states;

        final Materials materials;
        Verifier verifier;
        final int unknownKinds;

        Loaded(Schematic schematic, Placement placement, Blocks blocks) {
            this.schematic = schematic;
            this.placement = placement;
            List<BlockSpec> palette = schematic.palette();
            baseStates = new int[palette.size()];
            states = new int[palette.size()];
            int unknown = 0;
            for (int i = 0; i < baseStates.length; i++) {
                BlockSpec spec = palette.get(i);
                baseStates[i] = spec.isNothing()
                        ? Blocks.UNKNOWN
                        : blocks.state(spec.name(), spec.properties(), schematic.dataVersion());
                if (!spec.isNothing() && baseStates[i] == Blocks.UNKNOWN) {
                    unknown++;
                }
            }
            unknownKinds = unknown;
            materials = new Materials(schematic, baseStates, blocks);
            verifier = place(blocks);
        }

        /** Works the states out again for how it's placed now, and starts comparing afresh. */
        Verifier place(Blocks blocks) {
            for (int i = 0; i < states.length; i++) {
                int base = baseStates[i];
                states[i] = base == Blocks.UNKNOWN || blocks.isAir(base)
                        ? base
                        : blocks.transform(base, placement.mirror(), placement.turns());
            }
            verifier = new Verifier(placement, states, blocks);
            return verifier;
        }
    }

    /** Schematics, off until the player turns it on. */
    public SchematicsModule() {
        super(
                "schematics",
                "Schematics",
                "Places a schematic in the world as ghost blocks to build by.",
                Category.UTILITY);
        hud(status);
        hud(materials);
        hud(toolPanel);
        on(Events.TICK, this::tick);
        on(Events.WORLD, this::draw);
        on(Events.LEAVE, this::left);
        on(Events.TOOL_CLICK, this::toolClick);
        ghosts.onChange(this::ghostsChanged);
        layers.onChange(this::layersChanged);
        toolKey.onChange(toolPanel::changed);
    }

    @Override
    protected void onDisable() {
        dropTool();
    }

    /** The game, for the HUD elements. */
    Game game() {
        return system().game();
    }

    /** Whether a schematic is loaded. */
    boolean isLoaded() {
        return loaded != null;
    }

    @Nullable
    Loaded loaded() {
        return loaded;
    }

    /** Whether the player is in the schematic's dimension (as of the last tick), where it's drawn. */
    boolean isHere() {
        return inDimension;
    }

    /** The layer drawn, in world y. */
    int layer() {
        return layer;
    }

    private void chooseFile() {
        system().game().chooseFile(Lang.tr("Choose a schematic"), FOLDER, SchematicFiles.EXTENSIONS, this::load);
    }

    /** Reads {@code bytes}, the file {@code fileName}, and places it where the player stands. */
    void load(String fileName, byte[] bytes) {
        Schematic schematic;
        try {
            schematic = SchematicFiles.read(fileName, bytes);
        } catch (SchematicException e) {
            system().game()
                    .showMessage(name(), Lang.format("Couldn't load %s: %s", fileName, String.valueOf(e.getMessage())));
            return;
        }
        PlayerView player = system().game().player();
        int x = player == null ? 0 : floor(player.x());
        int y = player == null ? 64 : floor(player.y());
        int z = player == null ? 0 : floor(player.z());
        String in = player == null ? null : player.dimension();
        Loaded now = new Loaded(
                schematic,
                new Placement(schematic, in, x, y, z),
                system().game().blocks());
        loaded = now;
        inDimension = true;
        layer = y;
        ghostRevision++;
        String message = Lang.format(
                "%s, %s x %s x %s, placed where you stand.",
                schematic.name(), schematic.sizeX(), schematic.sizeY(), schematic.sizeZ());
        if (now.unknownKinds == 1) {
            message += " " + Lang.tr("1 block isn't in this version: left out.");
        } else if (now.unknownKinds > 1) {
            message += " " + Lang.format("%s blocks aren't in this version: left out.", now.unknownKinds);
        }
        system().game().showMessage(name(), message);
        status.changed();
        materials.changed();
    }

    /** What the mouse does now. */
    Tool tool() {
        return tool;
    }

    Selection selection() {
        return selection;
    }

    /** The area being saved, or null. */
    @Nullable
    AreaReader reader() {
        return reader;
    }

    /** What the tool key is called on the player's keyboard. */
    String toolKeyName() {
        return system().game().keyName(toolKey.get());
    }

    private boolean hasArea() {
        return selection.isComplete();
    }

    private void say(String message) {
        system().game().showMessage(name(), message);
    }

    /** Takes the tool out to pick an area's corners, and shows the world. */
    void startSelecting() {
        PlayerView player = system().game().player();
        if (player == null) {
            say(Lang.tr("Join a world first."));
            return;
        }
        takeOut(Tool.SELECT, player.dimension());
    }

    /** Takes the tool out to move the schematic, and shows the world. */
    void startMoving() {
        Loaded now = loaded;
        PlayerView player = system().game().player();
        if (now == null) {
            return;
        }
        if (player == null) {
            say(Lang.tr("Join a world first."));
            return;
        }
        if (!now.placement.isIn(player.dimension())) {
            say(Lang.tr("It's in another dimension: Place brings it here."));
            return;
        }
        takeOut(Tool.MOVE, player.dimension());
    }

    private void takeOut(Tool next, String in) {
        // The buttons work with the module off, but nothing of it shows then.
        setEnabled(true);
        if (reader == null && !in.equals(toolDimension)) {
            selection.clear();
            toolDimension = in;
        }
        tool = next;
        aimed = false;
        toolPanel.changed();
        system().game().closeScreen();
    }

    /** Gives the mouse back to the game; an area picked is forgotten, a file being saved isn't. */
    private void putAway() {
        tool = Tool.NONE;
        selection.clear();
        toolPanel.changed();
    }

    /** {@link #putAway}, and the area being saved given up: the world it's in is gone. */
    private void dropTool() {
        putAway();
        if (reader != null) {
            reader = null;
            say(Lang.tr("Saving stopped: the area is out of sight."));
        }
    }

    private void toolKeyPressed() {
        switch (tool) {
            case NONE -> {
                if (loaded != null && !sneaking()) {
                    startMoving();
                } else {
                    startSelecting();
                }
            }
            case SELECT -> {
                if (selection.isComplete() && !sneaking()) {
                    askToSave();
                } else {
                    putAway();
                }
            }
            case MOVE -> putAway();
        }
    }

    /** A click with the tool out: it's the tool's, not the game's. */
    private boolean toolClick(int button) {
        PlayerView player = system().game().player();
        boolean right = button == ClickListener.RIGHT;
        if (tool == Tool.NONE || player == null || (!right && button != ClickListener.LEFT)) {
            return false;
        }
        if (tool == Tool.SELECT) {
            aim(player);
            selection.pick(right ? 1 : 0, aim);
            toolPanel.changed();
        } else if (!inDimension) {
            say(Lang.tr("It's in another dimension: Place brings it here."));
        } else if (sneaking()) {
            turn(right ? 1 : -1);
        } else {
            push(player, right ? 1 : -1);
        }
        return true;
    }

    /** Works out the block a click would pick: the one looked at, else the one the player stands in. */
    private void aim(PlayerView player) {
        if (!system().game().lookingAt(TOOL_RANGE, aim)) {
            aim[0] = floor(player.x());
            aim[1] = floor(player.y());
            aim[2] = floor(player.z());
        }
        aimed = true;
    }

    /** Asks what to call the selected area's file, then saves it. */
    private void askToSave() {
        if (!selection.isComplete()) {
            return;
        }
        if (reader != null) {
            say(Lang.tr("Still saving the last area."));
            return;
        }
        if (selection.volume() > AreaReader.MAX_BLOCKS) {
            say(Lang.format("%s is too big to save: %s blocks at most.", selection.sizeText(), AreaReader.MAX_BLOCKS));
            return;
        }
        system().game()
                .askText(
                        Lang.tr("Save the area"),
                        Lang.tr("What to call the file. Entities and what chests hold aren't saved."),
                        Lang.tr("My build"),
                        this::save);
    }

    /** Starts reading the selected area for the file {@code typed}; the tool goes away. */
    private void save(String typed) {
        if (!selection.isComplete()) {
            return;
        }
        String name = AreaReader.fileName(typed, "schematic");
        try {
            reader = new AreaReader(name, selection, system().game().blocks().dataVersion());
        } catch (SchematicException e) {
            say(Lang.format("Couldn't save %s.", name));
            return;
        }
        setEnabled(true);
        putAway();
        system().game().closeScreen();
    }

    /** Reads on; the file is written once everything's read. */
    private void readArea(AreaReader now) {
        toolPanel.changed();
        if (!now.read(system().game().blocks())) {
            return;
        }
        reader = null;
        Schematic built = now.schematic();
        if (built.blockCount() == 0) {
            say(Lang.tr("There are no blocks between the corners."));
            return;
        }
        String saved = system().game()
                .saveFile(
                        FOLDER,
                        now.name + LitematicWriter.EXTENSION,
                        LitematicWriter.write(built, System.currentTimeMillis()));
        if (saved == null) {
            say(Lang.format("Couldn't save %s.", now.name));
            return;
        }
        String message = Lang.format("Saved %s. Load it with Choose...", saved);
        if (now.unloaded() > 0) {
            message += " " + Lang.format("%s blocks were too far away and are left out.", now.unloaded());
        }
        say(message);
    }

    private void unloadSchematic() {
        loaded = null;
        if (tool == Tool.MOVE) {
            putAway();
        }
        ghostRevision++;
        status.changed();
        materials.changed();
    }

    private boolean sneaking() {
        return system().game().isDown(GameKey.SNEAK);
    }

    private void moveHere() {
        Loaded now = loaded;
        PlayerView player = system().game().player();
        if (now == null || player == null) {
            return;
        }
        now.placement.moveTo(player.dimension());
        now.placement.moveTo(floor(player.x()), floor(player.y()), floor(player.z()));
        inDimension = true;
        placed(now);
    }

    /** Moves it a block the way the player faces, or back while they sneak. */
    private void nudge() {
        Loaded now = loaded;
        PlayerView player = system().game().player();
        if (now == null || player == null) {
            return;
        }
        shift(now, player, sneaking() ? -1 : 1);
    }

    /** Moves it {@code step} blocks the way the player looks, up and down too. */
    private void push(PlayerView player, int step) {
        Loaded now = loaded;
        if (now == null) {
            return;
        }
        if (Math.abs(player.pitch()) > STEEP) {
            raise(player.pitch() > 0 ? -step : step);
        } else {
            shift(now, player, step);
        }
    }

    /** Moves it {@code step} blocks along the heading's nearest of north, east, south, west. */
    private void shift(Loaded now, PlayerView player, int step) {
        int facing = Math.floorMod(Math.round(player.heading() / 90.0F), 4);
        int dx = facing == 1 ? step : facing == 3 ? -step : 0;
        int dz = facing == 2 ? step : facing == 0 ? -step : 0;
        now.placement.moveBy(dx, 0, dz);
        placed(now);
    }

    private void raise(int blocks) {
        Loaded now = loaded;
        if (now == null) {
            return;
        }
        now.placement.moveBy(0, blocks, 0);
        layer += blocks;
        placed(now);
    }

    void turn(int quarterTurns) {
        Loaded now = loaded;
        if (now == null) {
            return;
        }
        now.placement.turn(quarterTurns);
        placed(now);
    }

    void nextMirror() {
        Loaded now = loaded;
        if (now == null) {
            return;
        }
        now.placement.mirror(
                switch (now.placement.mirror()) {
                    case NONE -> Mirror.X;
                    case X -> Mirror.Z;
                    case Z -> Mirror.NONE;
                });
        placed(now);
    }

    private void moveLayer(int by) {
        Loaded now = loaded;
        if (now == null) {
            return;
        }
        if (layers.get() == Layers.ALL) {
            layers.set(Layers.ONE);
        }
        layer = Math.max(now.placement.minY(), Math.min(now.placement.maxY() - 1, layer + by));
        ghostRevision++;
        status.changed();
    }

    /** It moved, turned or mirrored: everything's worked out again. */
    private void placed(Loaded now) {
        now.place(system().game().blocks());
        layer = Math.max(now.placement.minY(), Math.min(now.placement.maxY() - 1, layer));
        ghostRevision++;
        status.changed();
        materials.changed();
    }

    private void ghostsChanged() {
        ghostRevision++;
    }

    private void layersChanged() {
        Loaded now = loaded;
        PlayerView player = system().game().player();
        if (now != null && layers.get() != Layers.ALL && player != null) {
            // Start at the player's feet: the layer they're likely building.
            layer = Math.max(now.placement.minY(), Math.min(now.placement.maxY() - 1, floor(player.y())));
        }
        ghostRevision++;
        status.changed();
    }

    /** Whether world layer {@code y} is drawn. */
    boolean shows(int y) {
        return switch (layers.get()) {
            case ALL -> true;
            case BELOW -> y <= layer;
            case ONE -> y == layer;
        };
    }

    /** The world changed under it: what was found is forgotten, and looked for again. */
    private void left() {
        dropTool();
        toolDimension = null;
        Loaded now = loaded;
        if (now != null) {
            now.place(system().game().blocks());
            ghostRevision++;
            materials.changed();
        }
    }

    private void tick() {
        Loaded now = loaded;
        PlayerView player = system().game().player();
        String in = player == null ? null : player.dimension();
        if (in != null && !in.equals(dimension)) {
            // Through a portal: the ghosts are made again, for none here or the schematic's there.
            ghostRevision++;
            status.changed();
            materials.changed();
        }
        dimension = in;
        inDimension = now == null || now.placement.isIn(in);
        if (player != null && in != null) {
            tickTool(player, in);
        }
        if (now == null || player == null || !inDimension) {
            return;
        }
        now.verifier.tick(floor(player.x()), floor(player.y()), floor(player.z()), range.get());
        if (++ticks % MATERIAL_TICKS == 0) {
            now.materials.refresh(now.verifier);
            status.changed();
            materials.changed();
        }
    }

    private void tickTool(PlayerView player, String in) {
        if (toolDimension != null && !toolDimension.equals(in)) {
            // Through a portal: the same coordinates are another place there.
            dropTool();
            toolDimension = null;
        }
        if (tool == Tool.SELECT) {
            aim(player);
        }
        AreaReader now = reader;
        if (now != null) {
            readArea(now);
        }
    }

    /** The picked corners, the area between them, and the block a click would pick. */
    private void drawTool(WorldCanvas canvas) {
        if (tool != Tool.SELECT) {
            return;
        }
        if (selection.isComplete()) {
            // Edges only: a fill hides the build being picked.
            canvas.box(
                    selection.min(0),
                    selection.min(1),
                    selection.min(2),
                    selection.max(0),
                    selection.max(1),
                    selection.max(2),
                    0xFF000000 | outlineColor.get(),
                    0);
        }
        for (int which = 0; which < 2; which++) {
            if (selection.has(which)) {
                block(
                        canvas,
                        selection.corner(which, 0),
                        selection.corner(which, 1),
                        selection.corner(which, 2),
                        which == 0 ? FIRST_COLOR : SECOND_COLOR);
            }
        }
        if (aimed) {
            block(canvas, aim[0], aim[1], aim[2], AIM_COLOR);
        }
    }

    private static void block(WorldCanvas canvas, int x, int y, int z, int argb) {
        canvas.box(x, y, z, x + 1, y + 1, z + 1, argb, 0);
    }

    private void draw(WorldCanvas canvas) {
        drawTool(canvas);
        Loaded now = loaded;
        if (now == null || !inDimension) {
            return;
        }
        Placement placement = now.placement;
        if (ghosts.get() != Ghosts.NONE) {
            canvas.ghosts(ghostView, Math.round(opacity.get() * 255 / 100.0F), range.get());
        }
        if (outline.get()) {
            canvas.box(
                    placement.minX(),
                    placement.minY(),
                    placement.minZ(),
                    placement.maxX(),
                    placement.maxY(),
                    placement.maxZ(),
                    0xFF000000 | outlineColor.get(),
                    0);
        }
        if (highlight.get()) {
            drawProblems(canvas, now.verifier);
        }
    }

    /** The wrong and extra blocks near the camera, as boxes. */
    private void drawProblems(WorldCanvas canvas, Verifier verifier) {
        int cx = floor(canvas.cameraX());
        int cy = floor(canvas.cameraY());
        int cz = floor(canvas.cameraZ());
        int reach = range.get();
        int boxes = 0;
        // Ring by ring outward, so the cap leaves out the farthest.
        int rings = (reach >> 4) + 1;
        for (int ring = 0; ring <= rings && boxes < MAX_BOXES; ring++) {
            for (int sy = (cy >> 4) - ring; sy <= (cy >> 4) + ring && boxes < MAX_BOXES; sy++) {
                for (int sz = (cz >> 4) - ring; sz <= (cz >> 4) + ring && boxes < MAX_BOXES; sz++) {
                    for (int sx = (cx >> 4) - ring; sx <= (cx >> 4) + ring && boxes < MAX_BOXES; sx++) {
                        int edge = Math.max(
                                Math.abs(sx - (cx >> 4)), Math.max(Math.abs(sy - (cy >> 4)), Math.abs(sz - (cz >> 4))));
                        if (edge != ring) {
                            continue;
                        }
                        Verifier.Section section = verifier.section(sx, sy, sz);
                        if (section != null && section.issueCount > 0) {
                            boxes = drawSection(canvas, section, cx, cy, cz, reach, boxes);
                        }
                    }
                }
            }
        }
    }

    private int drawSection(
            WorldCanvas canvas, Verifier.Section section, int cx, int cy, int cz, int reach, int boxes) {
        long reachSquared = (long) reach * reach;
        int count = boxes;
        for (int i = 0; i < section.issueCount && count < MAX_BOXES; i++) {
            int issue = section.issue(i);
            int at = issue >>> 3;
            int x = (section.sectionX << 4) | (at & 15);
            int y = (section.sectionY << 4) | (at >> 8);
            int z = (section.sectionZ << 4) | ((at >> 4) & 15);
            long dx = (long) x - cx;
            long dy = (long) y - cy;
            long dz = (long) z - cz;
            if (!shows(y) || dx * dx + dy * dy + dz * dz > reachSquared) {
                continue;
            }
            int rgb =
                    switch (issue & 7) {
                        case Verifier.WRONG_BLOCK -> wrongColor.get();
                        case Verifier.WRONG_STATE -> stateColor.get();
                        default -> extraColor.get();
                    };
            canvas.box(x, y, z, x + 1, y + 1, z + 1, 0xFF000000 | rgb, 0x40000000 | rgb);
            count++;
        }
        return count;
    }

    static int floor(double value) {
        return (int) Math.floor(value);
    }

    /** What the client meshes as ghosts: the placed schematic's blocks still to build, or all of them. */
    private final class GhostView implements BlockGhosts {

        @Override
        public int minX() {
            Loaded now = loaded;
            return now == null ? 0 : now.placement.minX();
        }

        @Override
        public int minY() {
            Loaded now = loaded;
            return now == null ? 0 : now.placement.minY();
        }

        @Override
        public int minZ() {
            Loaded now = loaded;
            return now == null ? 0 : now.placement.minZ();
        }

        @Override
        public int maxX() {
            Loaded now = loaded;
            return now == null ? 0 : now.placement.maxX();
        }

        @Override
        public int maxY() {
            Loaded now = loaded;
            return now == null ? 0 : now.placement.maxY();
        }

        @Override
        public int maxZ() {
            Loaded now = loaded;
            return now == null ? 0 : now.placement.maxZ();
        }

        @Override
        public int ghostAt(int x, int y, int z) {
            Loaded now = loaded;
            if (now == null || !inDimension || !shows(y)) {
                return Blocks.AIR;
            }
            int index = now.placement.indexAt(x, y, z);
            if (index == 0) {
                return Blocks.AIR;
            }
            int want = now.states[index];
            Blocks blocks = system().game().blocks();
            if (want == Blocks.UNKNOWN || blocks.isAir(want)) {
                return Blocks.AIR;
            }
            if (ghosts.get() == Ghosts.ALL) {
                return want;
            }
            int have = blocks.at(x, y, z);
            return have != Blocks.UNKNOWN && blocks.isAir(have) ? want : Blocks.AIR;
        }

        @Override
        public long revision(int sectionX, int sectionY, int sectionZ) {
            Loaded now = loaded;
            Verifier.Section section = now == null ? null : now.verifier.section(sectionX, sectionY, sectionZ);
            return ghostRevision << 32 | (section == null ? 0 : section.revision & 0xFFFFFFFFL);
        }
    }
}
