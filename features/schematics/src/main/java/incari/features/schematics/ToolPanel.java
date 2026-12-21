package incari.features.schematics;

import incari.framework.hud.Anchor;
import incari.framework.hud.HudCanvas;
import incari.framework.hud.Tone;
import incari.framework.lang.Lang;

/** What the mouse does while the tool is out, and the area picked so far: the tool explains itself. */
final class ToolPanel extends LinePanel {

    private final SchematicsModule module;

    ToolPanel(SchematicsModule module) {
        super("tool", "Schematic tool", Anchor.LEFT, 4, 0);
        this.module = module;
    }

    @Override
    public boolean isVisible() {
        return module.tool() != SchematicsModule.Tool.NONE || module.reader() != null;
    }

    @Override
    void build(HudCanvas canvas, boolean sample) {
        AreaReader reader = module.reader();
        SchematicsModule.Tool tool = sample ? SchematicsModule.Tool.SELECT : module.tool();
        switch (tool) {
            case SELECT -> select(canvas);
            case MOVE -> move(canvas);
            case NONE -> {}
        }
        if (reader != null) {
            add(canvas, Lang.format("Saving: %s", reader.percent() + "%"), Tone.ACCENT);
        }
    }

    private void select(HudCanvas canvas) {
        Selection area = module.selection();
        add(canvas, Lang.tr("Select an area"), Tone.ACCENT);
        add(canvas, Lang.tr("Left click: first corner"), area.has(0) ? Tone.POSITIVE : Tone.TEXT);
        add(canvas, Lang.tr("Right click: second corner"), area.has(1) ? Tone.POSITIVE : Tone.TEXT);
        if (area.isComplete()) {
            add(canvas, area.sizeText(), area.volume() > AreaReader.MAX_BLOCKS ? Tone.WARNING : Tone.TEXT);
            keys(canvas, "%s: save"); // lang
            if (module.toolKey.get().isBound()) {
                add(canvas, Lang.format("Sneak + %s: cancel", module.toolKeyName()), Tone.MUTED);
            }
        } else {
            add(canvas, Lang.tr("At the sky: your feet"), Tone.MUTED);
            keys(canvas, "%s: cancel"); // lang
        }
    }

    private void move(HudCanvas canvas) {
        add(canvas, Lang.tr("Move and turn"), Tone.ACCENT);
        add(canvas, Lang.tr("Right click: push"), Tone.TEXT);
        add(canvas, Lang.tr("Left click: pull"), Tone.TEXT);
        add(canvas, Lang.tr("Sneak + right: turn right"), Tone.TEXT);
        add(canvas, Lang.tr("Sneak + left: turn left"), Tone.TEXT);
        keys(canvas, "%s: done"); // lang
    }

    /** What the tool key does now; with none bound, where the buttons are. */
    private void keys(HudCanvas canvas, String does) {
        add(
                canvas,
                module.toolKey.get().isBound()
                        ? Lang.format(does, module.toolKeyName())
                        : Lang.tr("Finish in the settings"),
                Tone.TEXT);
    }
}
