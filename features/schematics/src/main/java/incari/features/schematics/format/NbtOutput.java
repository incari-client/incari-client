package incari.features.schematics.format;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.zip.GZIPOutputStream;

/**
 * Writes the game's binary NBT, gzipped, a field at a time as {@link Nbt} reads it back: nothing is
 * kept but the packed bytes, so a big schematic needs no second copy in memory.
 */
final class NbtOutput {

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final DataOutputStream out;

    /** A file with its root compound open. */
    NbtOutput() throws IOException {
        out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(bytes), 1 << 16));
        compound("");
    }

    private void field(int type, String name) throws IOException {
        out.writeByte(type);
        out.writeUTF(name);
    }

    /** Opens a compound: what's written next is in it, up to its {@link #end}. */
    void compound(String name) throws IOException {
        field(10, name);
    }

    /** Closes the compound (or list element) opened last. */
    void end() throws IOException {
        out.writeByte(0);
    }

    /** A list of {@code count} compounds: each's fields follow, with an {@link #end} each. */
    void compounds(String name, int count) throws IOException {
        field(9, name);
        out.writeByte(10);
        out.writeInt(count);
    }

    void integer(String name, int value) throws IOException {
        field(3, name);
        out.writeInt(value);
    }

    void number(String name, long value) throws IOException {
        field(4, name);
        out.writeLong(value);
    }

    void string(String name, String value) throws IOException {
        field(8, name);
        out.writeUTF(value);
    }

    /** Packed numbers, as a long array. */
    void packed(String name, PackedArray values) throws IOException {
        field(12, name);
        int count = PackedArray.longsFor(values.bits(), values.length());
        out.writeInt(count);
        for (int i = 0; i < count; i++) {
            out.writeLong(values.word(i));
        }
    }

    /** Three ints in a compound: {@code x}, {@code y}, {@code z}. */
    void xyz(String name, int x, int y, int z) throws IOException {
        compound(name);
        integer("x", x);
        integer("y", y);
        integer("z", z);
        end();
    }

    /** Closes the root, and gives the file. */
    byte[] finish() throws IOException {
        end();
        out.close();
        return bytes.toByteArray();
    }
}
