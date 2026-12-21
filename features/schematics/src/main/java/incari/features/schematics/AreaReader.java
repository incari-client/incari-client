package incari.features.schematics;

import incari.features.schematics.format.BlockSpec;
import incari.features.schematics.format.Schematic;
import incari.features.schematics.format.SchematicException;
import incari.framework.game.Blocks;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads a selected area of the world into a {@link Schematic}, so many blocks a tick: a big build
 * read at once would stop a Chromebook's game for a second or more. Where the client has no chunk
 * the schematic wants nothing, and {@link #unloaded} counts it.
 */
final class AreaReader {

    /** The most blocks an area may hold: a cube about 160 blocks a side. */
    static final int MAX_BLOCKS = 1 << 22;

    /** Blocks read a tick, at most. */
    static final int PER_TICK = 1 << 16;

    /** What the file will be called, without its extension. */
    final String name;

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int sizeX;
    private final int sizeZ;
    private final int volume;
    private final Schematic.Builder builder;

    /** The palette index of each state seen so far. */
    private final Map<Integer, Integer> indices = new HashMap<>();

    private int next;
    private int unloaded;

    /** Reads {@code area}, which may be picked anew meanwhile. */
    AreaReader(String name, Selection area, int dataVersion) throws SchematicException {
        this.name = name;
        minX = area.min(0);
        minY = area.min(1);
        minZ = area.min(2);
        sizeX = area.size(0);
        sizeZ = area.size(2);
        builder = new Schematic.Builder(sizeX, area.size(1), sizeZ);
        volume = sizeX * area.size(1) * sizeZ;
        builder.describe(name, "", "Litematic", dataVersion);
    }

    /** Reads the next blocks; true once all are read. */
    boolean read(Blocks blocks) {
        int end = (int) Math.min(volume, (long) next + PER_TICK);
        // Most blocks are their neighbour's: the map is asked only when the state changes.
        int lastState = Blocks.UNKNOWN;
        int lastIndex = 0;
        int layer = sizeX * sizeZ;
        for (; next < end; next++) {
            int x = next % sizeX;
            int z = next / sizeX % sizeZ;
            int y = next / layer;
            int state = blocks.at(minX + x, minY + y, minZ + z);
            if (state == Blocks.UNKNOWN) {
                unloaded++;
                continue;
            }
            if (state != lastState) {
                Integer index = indices.get(state);
                if (index == null) {
                    index = builder.index(BlockSpec.parse(blocks.text(state)));
                    indices.put(state, index);
                }
                lastState = state;
                lastIndex = index;
            }
            builder.set(x, y, z, lastIndex);
        }
        return next == volume;
    }

    /** How much is read, 0 to 100. */
    int percent() {
        return (int) (100L * next / volume);
    }

    /** How many blocks the client didn't have. */
    int unloaded() {
        return unloaded;
    }

    /** What was read. */
    Schematic schematic() {
        return builder.build();
    }

    /**
     * What the player typed, as a file name every system takes: letters and digits of any language,
     * spaces and {@code -_.()}; anything else is a {@code _}. {@code fallback} if nothing's left.
     */
    static String fileName(String typed, String fallback) {
        StringBuilder name = new StringBuilder();
        String text = typed.strip();
        for (int i = 0; i < text.length() && name.length() < 64; i++) {
            char c = text.charAt(i);
            boolean dot = c == '.' && name.length() > 0;
            name.append(Character.isLetterOrDigit(c) || dot || " -_()".indexOf(c) >= 0 ? c : '_');
        }
        // Windows drops a name's last dots and spaces.
        int end = name.length();
        while (end > 0 && (name.charAt(end - 1) == '.' || name.charAt(end - 1) == ' ')) {
            end--;
        }
        return end == 0 ? fallback : name.substring(0, end);
    }
}
