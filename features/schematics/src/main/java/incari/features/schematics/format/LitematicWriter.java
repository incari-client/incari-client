package incari.features.schematics.format;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Writes a schematic as a {@code .litematic} (ADR 0066) of one region, as {@link LitematicReader}
 * reads it. The palette starts with air, as real files' do; where the schematic wants nothing is air
 * too. Blocks only: no entities, and none of what a chest or a sign holds.
 */
public final class LitematicWriter {

    /** The file's extension. */
    public static final String EXTENSION = ".litematic";

    /** The format's version for files since 1.18; later ones differ only in how items are kept. */
    private static final int VERSION = 6;

    private LitematicWriter() {}

    /** {@code schematic}'s file, made at {@code millis} (since 1970). */
    public static byte[] write(Schematic schematic, long millis) {
        List<BlockSpec> palette = new ArrayList<>();
        palette.add(BlockSpec.AIR);
        int[] indices = new int[schematic.palette().size()];
        for (int i = 0; i < indices.length; i++) {
            BlockSpec spec = schematic.palette().get(i);
            if (!spec.isNothing() && !spec.equals(BlockSpec.AIR)) {
                indices[i] = palette.size();
                palette.add(spec);
            }
        }
        int sizeX = schematic.sizeX();
        int sizeY = schematic.sizeY();
        int sizeZ = schematic.sizeZ();
        PackedArray blocks = new PackedArray(PackedArray.bitsFor(palette.size(), 2), sizeX * sizeY * sizeZ);
        int at = 0;
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    blocks.set(at++, indices[schematic.at(x, y, z)]);
                }
            }
        }
        try {
            NbtOutput out = new NbtOutput();
            out.integer("Version", VERSION);
            out.integer("SubVersion", 1);
            out.integer("MinecraftDataVersion", schematic.dataVersion());
            out.compound("Metadata");
            out.string("Name", schematic.name());
            out.string("Author", schematic.author());
            out.string("Description", "");
            out.integer("RegionCount", 1);
            out.integer("TotalVolume", blocks.length());
            out.integer("TotalBlocks", schematic.blockCount());
            out.number("TimeCreated", millis);
            out.number("TimeModified", millis);
            out.xyz("EnclosingSize", sizeX, sizeY, sizeZ);
            out.end();
            out.compound("Regions");
            out.compound(schematic.name());
            out.xyz("Position", 0, 0, 0);
            out.xyz("Size", sizeX, sizeY, sizeZ);
            out.compounds("BlockStatePalette", palette.size());
            for (BlockSpec spec : palette) {
                out.string("Name", spec.name());
                if (!spec.properties().isEmpty()) {
                    out.compound("Properties");
                    for (Map.Entry<String, String> property : spec.properties().entrySet()) {
                        out.string(property.getKey(), property.getValue());
                    }
                    out.end();
                }
                out.end();
            }
            out.packed("BlockStates", blocks);
            out.compounds("TileEntities", 0);
            out.compounds("Entities", 0);
            out.compounds("PendingBlockTicks", 0);
            out.compounds("PendingFluidTicks", 0);
            out.end();
            out.end();
            return out.finish();
        } catch (IOException e) {
            // Written to memory: nothing to fail but the JDK's streams.
            throw new UncheckedIOException(e);
        }
    }
}
