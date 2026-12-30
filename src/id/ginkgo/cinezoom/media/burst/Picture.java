package id.ginkgo.cinezoom.media.burst;

/** Pixels as ARGB ints. Rows may be read from several threads at once. */
public interface Picture {
    int width();

    int height();

    void read(int[] into, int firstRow, int rows);

    void write(int[] from, int firstRow, int rows);
}
