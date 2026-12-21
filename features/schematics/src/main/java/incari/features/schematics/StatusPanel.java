package incari.features.schematics;

import incari.framework.game.Mirror;
import incari.framework.game.PlayerView;
import incari.framework.hud.Anchor;
import incari.framework.hud.HudCanvas;
import incari.framework.hud.Tone;
import incari.framework.lang.Lang;
import org.jspecify.annotations.Nullable;

/** The loaded schematic, how far it's built and how it's placed, in a few lines. */
final class StatusPanel extends LinePanel {

    private final SchematicsModule module;

    StatusPanel(SchematicsModule module) {
        super("status", "Schematic", Anchor.TOP_LEFT, 4, 60);
        this.module = module;
    }

    @Override
    public boolean isVisible() {
        return module.isLoaded();
    }

    @Override
    void build(HudCanvas canvas, boolean sample) {
        SchematicsModule.Loaded now = module.loaded();
        if (now == null) {
            if (sample) {
                add(canvas, Lang.tr("Castle"), Tone.ACCENT);
                add(canvas, Lang.format("%s of %s placed", 1200, 4000), Tone.TEXT);
                add(canvas, Lang.format("%s wrong", 3), Tone.WARNING);
            }
            return;
        }
        add(canvas, now.schematic.name(), Tone.ACCENT);
        Verifier verifier = now.verifier;
        int total = now.schematic.blockCount();
        add(canvas, Lang.format("%s of %s placed", Math.min(verifier.right(), total), total), Tone.TEXT);
        int wrong = verifier.wrongBlocks() + verifier.wrongStates();
        int extra = verifier.extra();
        if (wrong > 0 && extra > 0) {
            add(canvas, Lang.format("%s wrong, %s extra", wrong, extra), Tone.WARNING);
        } else if (wrong > 0) {
            add(canvas, Lang.format("%s wrong", wrong), Tone.WARNING);
        } else if (extra > 0) {
            add(canvas, Lang.format("%s extra", extra), Tone.WARNING);
        } else if (verifier.lookedAtAll() && verifier.right() >= total) {
            add(canvas, Lang.tr("Finished"), Tone.POSITIVE);
        }
        Placement placement = now.placement;
        String corner = placement.minX() + " " + placement.minY() + " " + placement.minZ();
        int degrees = placement.turns() * 90;
        boolean mirrored = placement.mirror() != Mirror.NONE;
        String placed;
        if (degrees != 0 && mirrored) {
            placed = Lang.format("%s, turned %s°, mirrored", corner, degrees);
        } else if (degrees != 0) {
            placed = Lang.format("%s, turned %s°", corner, degrees);
        } else if (mirrored) {
            placed = Lang.format("%s, mirrored", corner);
        } else {
            placed = corner;
        }
        add(canvas, placed, Tone.MUTED);
        if (!module.isHere()) {
            add(canvas, where(placement.dimension()), Tone.WARNING);
        }
        if (module.layers.get() != SchematicsModule.Layers.ALL) {
            add(
                    canvas,
                    module.layers.get() == SchematicsModule.Layers.ONE
                            ? Lang.format("Layer %s", module.layer())
                            : Lang.format("Up to layer %s", module.layer()),
                    Tone.MUTED);
        }
    }

    /** Where it's placed, for a player in another dimension: "In the Overworld", translated. */
    static String where(@Nullable String dimension) {
        if (PlayerView.OVERWORLD.equals(dimension)) {
            return Lang.tr("In the Overworld");
        }
        if (PlayerView.NETHER.equals(dimension)) {
            return Lang.tr("In the Nether");
        }
        if (PlayerView.END.equals(dimension)) {
            return Lang.tr("In the End");
        }
        return Lang.tr("In another dimension");
    }
}
