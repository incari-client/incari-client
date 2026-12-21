package incari.features.schematics;

import incari.framework.hud.Anchor;
import incari.framework.hud.HudCanvas;
import incari.framework.hud.HudElement;
import incari.framework.hud.TextElement;
import incari.framework.hud.Tone;
import incari.framework.lang.Lang;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A few lines of text on a background. The lines are made again only when something they say
 * changed ({@link #changed}) or the language did, not each frame.
 */
abstract class LinePanel extends HudElement {

    /** The widest a line may be before it's cut short. */
    static final int MAX_WIDTH = 170;

    private final List<String> lines = new ArrayList<>();
    private final List<Tone> tones = new ArrayList<>();
    private boolean stale = true;
    private boolean editingLines;
    private @Nullable String language;

    LinePanel(String id, String name, Anchor anchor, int x, int y) {
        super(id, name, anchor, x, y);
    }

    /** Adds the lines ({@link #add}); with {@code sample}, made-up ones for the HUD editor. */
    abstract void build(HudCanvas canvas, boolean sample);

    /** What it says may have changed: its lines are made again when next drawn. */
    final void changed() {
        stale = true;
    }

    @SuppressWarnings("ReferenceEquality") // Lang hands out the same String until the language changes.
    private List<String> lines(HudCanvas canvas) {
        boolean sample = canvas.editing() && !isVisible();
        // A line a panel always has: another String means another language.
        String now = Lang.tr("%s of %s placed");
        if (stale || sample != editingLines || now != language) {
            stale = false;
            editingLines = sample;
            language = now;
            lines.clear();
            tones.clear();
            build(canvas, sample);
        }
        return lines;
    }

    final void add(HudCanvas canvas, String line, Tone tone) {
        lines.add(fit(canvas, line));
        tones.add(tone);
    }

    /** {@code text} cut short with an ellipsis to fit {@link #MAX_WIDTH}. */
    static String fit(HudCanvas canvas, String text) {
        if (canvas.textWidth(text) <= MAX_WIDTH) {
            return text;
        }
        String cut = text;
        while (!cut.isEmpty() && canvas.textWidth(cut + "...") > MAX_WIDTH) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut.strip() + "...";
    }

    @Override
    public int width(HudCanvas canvas) {
        int width = 0;
        for (String line : lines(canvas)) {
            width = Math.max(width, canvas.textWidth(line));
        }
        return width == 0 ? 0 : width + TextElement.PAD_X * 2;
    }

    @Override
    public int height(HudCanvas canvas) {
        int count = lines(canvas).size();
        return count == 0 ? 0 : count * canvas.lineHeight() + TextElement.PAD_Y * 2 - 1;
    }

    @Override
    public void draw(HudCanvas canvas) {
        List<String> text = lines(canvas);
        if (text.isEmpty()) {
            return;
        }
        canvas.fill(0, 0, width(canvas), height(canvas), Tone.BACKGROUND);
        for (int i = 0; i < text.size(); i++) {
            canvas.text(text.get(i), TextElement.PAD_X, TextElement.PAD_Y + i * canvas.lineHeight(), tones.get(i));
        }
    }
}
