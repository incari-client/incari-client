package incari.features.schematics;

/**
 * The area the player picks to save: two opposite corners, in any order, both blocks in it. Each
 * corner is picked on its own and may be picked again.
 */
final class Selection {

    private final int[][] corners = new int[2][3];
    private final boolean[] picked = new boolean[2];

    /** Puts corner {@code which} (0 or 1) at {@code block}'s x, y, z. */
    void pick(int which, int[] block) {
        System.arraycopy(block, 0, corners[which], 0, 3);
        picked[which] = true;
    }

    /** Whether corner {@code which} is picked. */
    boolean has(int which) {
        return picked[which];
    }

    /** Whether both are: there's an area. */
    boolean isComplete() {
        return picked[0] && picked[1];
    }

    void clear() {
        picked[0] = false;
        picked[1] = false;
    }

    /** Corner {@code which}'s block on {@code axis} (0 x, 1 y, 2 z). */
    int corner(int which, int axis) {
        return corners[which][axis];
    }

    /** The area's lowest block on {@code axis}. */
    int min(int axis) {
        return Math.min(corners[0][axis], corners[1][axis]);
    }

    /** One past its highest. */
    int max(int axis) {
        return Math.max(corners[0][axis], corners[1][axis]) + 1;
    }

    int size(int axis) {
        return max(axis) - min(axis);
    }

    long volume() {
        return (long) size(0) * size(1) * size(2);
    }

    /** "12 x 5 x 9". */
    String sizeText() {
        return size(0) + " x " + size(1) + " x " + size(2);
    }
}
