package etcodehome.freeterraforged.world.worldgen.geology;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * Compact, reusable run-length buffer of descending contiguous {@code [bottomY..topY]} spans
 * for a single vertical column. Eliminates per-block object array fills (and GC write barriers)
 * while enabling O(1) span skips and single-lookup palette writes during surface generation.
 */
public final class ColumnSpans {
    private int[] topY = new int[128];
    private int[] bottomY = new int[128];
    private BlockState[] states = new BlockState[128];
    private int count;
    private boolean anyGravel;
    private int cursor;

    public void reset() {
        this.count = 0;
        this.anyGravel = false;
        this.cursor = 0;
    }

    public void add(int top, int bottom, @Nullable BlockState state) {
        if (top < bottom) {
            return;
        }
        int n = this.count;
        if (n > 0 && this.states[n - 1] == state && this.bottomY[n - 1] == top + 1) {
            this.bottomY[n - 1] = bottom;
            return;
        }
        if (n == this.topY.length) {
            int newLen = n << 1;
            this.topY = Arrays.copyOf(this.topY, newLen);
            this.bottomY = Arrays.copyOf(this.bottomY, newLen);
            this.states = Arrays.copyOf(this.states, newLen);
        }
        this.topY[n] = top;
        this.bottomY[n] = bottom;
        this.states[n] = state;
        this.count = n + 1;
        if (state != null && state.is(Blocks.GRAVEL)) {
            this.anyGravel = true;
        }
    }

    public int count() {
        return this.count;
    }

    public boolean anyGravel() {
        return this.anyGravel;
    }

    public int[] topYs() {
        return this.topY;
    }

    public int[] bottomYs() {
        return this.bottomY;
    }

    public BlockState[] states() {
        return this.states;
    }

    /**
     * Returns the {@link BlockState} covering {@code y}, or {@code null} if not covered.
     * Optimized for monotonic descending queries via a cached span cursor.
     */
    public @Nullable BlockState get(int y) {
        int n = this.count;
        if (n == 0) {
            return null;
        }
        int idx = this.cursor;
        if (idx < n) {
            int top = this.topY[idx];
            int bot = this.bottomY[idx];
            if (y <= top) {
                if (y >= bot) {
                    return this.states[idx];
                }
                int next = idx + 1;
                if (next < n && y <= this.topY[next] && y >= this.bottomY[next]) {
                    this.cursor = next;
                    return this.states[next];
                }
            }
        }
        int lo = 0;
        int hi = n - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (y > this.topY[mid]) {
                hi = mid - 1;
            } else if (y < this.bottomY[mid]) {
                lo = mid + 1;
            } else {
                this.cursor = mid;
                return this.states[mid];
            }
        }
        return null;
    }

    /**
     * Returns the lowest span index whose {@code bottomY <= y}, or {@code count} if none.
     */
    public int firstIndexAtOrBelow(int y) {
        int n = this.count;
        if (n == 0 || y < this.bottomY[n - 1]) {
            return n;
        }
        if (y >= this.bottomY[0]) {
            return 0;
        }
        int lo = 0;
        int hi = n - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (this.bottomY[mid] > y) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }
}
