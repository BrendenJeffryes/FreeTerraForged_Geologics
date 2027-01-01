package etcodehome.freeterraforged.world.worldgen;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Direct palette-ID bulk operations on {@code PalettedContainer<BlockState>} for single-owner
 * chunk generation ({@code doFill} and {@code buildSurface}), resolving palette IDs once per
 * section/cell instead of repeating linear palette scans and {@code valueFor} decodes per block.
 */
public interface IPalettedContainerBulk {
	/**
	 * Fills a {@code 4x8x4} cell {@code [lx0..lx0+3] x [ly0..ly0+7] x [lz0..lz0+3]} with {@code stone}.
	 * Returns the count of {@code air} blocks replaced by {@code stone}, or {@code -1} if a rare
	 * pre-existing block other than {@code air} or {@code stone} was encountered (caller falls back
	 * to {@code LevelChunkSection.setBlockState} for exact counter maintenance).
	 */
	int freeterraforged$fillCell4x8x4Stone(int lx0, int ly0, int lz0, BlockState stone, BlockState air);

	/**
	 * Replaces every occurrence of {@code expected} in the vertical column slice
	 * {@code (lx, lyBottom..lyTop, lz)} with {@code replacement}, resolving both palette IDs once.
	 * Caller guarantees {@code expected} and {@code replacement} share identical section-counter
	 * invariants (plain opaque non-fluid, non-ticking rock).
	 */
	void freeterraforged$replaceColumnSpan(int lx, int lz, int lyTop, int lyBottom, BlockState expected, BlockState replacement);

	/**
	 * Replaces every occurrence of {@code expected} in the vertical column slice
	 * {@code [secBottom..secTop]} at {@code (lx, lz)} using descending run-length spans
	 * {@code (spanTopY, spanBottomY, spanStates)} starting at {@code spanIdx} (substituting
	 * {@code fallbackState} for null entries). Skips {@code expected} spans in O(1), resolves
	 * each span's palette ID once using the caller-owned per-section cache, and returns the
	 * updated span index for the next section below.
	 */
	int freeterraforged$replaceColumnSpans(
			int lx,
			int lz,
			int secTop,
			int secBottom,
			int secBaseY,
			BlockState expected,
			BlockState fallbackState,
			int[] spanTopY,
			int[] spanBottomY,
			BlockState[] spanStates,
			int spanCount,
			int spanIdx,
			Object[] palOwner,
			BlockState[] palKeys,
			int[] palIds
	);

	/**
	 * Replaces every rock block matching {@code stone}, optionally {@code deepslate} (at
	 * {@code y <= deepslateMaxY} when {@code !oreCompatibleOnly}), and optionally
	 * {@code extraTargetPredicate} (when {@code replaceExtra}) in the vertical column slice
	 * {@code [secBottom..secTop]} at {@code (lx, lz)} using descending run-length spans.
	 * Builds a per-section 64-bit palette-ID mask once per palette resize so multi-target
	 * sections (y=0..15 stone/deepslate transition and Badlands terracotta bands) execute at
	 * raw bit-storage speed with zero per-block {@code PalettedContainer.get}/{@code idFor}.
	 */
	int freeterraforged$replaceColumnSpansMulti(
			int lx,
			int lz,
			int secTop,
			int secBottom,
			int secBaseY,
			BlockState stone,
			BlockState deepslate,
			int deepslateMaxY,
			boolean oreCompatibleOnly,
			boolean replaceExtra,
			java.util.function.Predicate<BlockState> extraTargetPredicate,
			int[] spanTopY,
			int[] spanBottomY,
			BlockState[] spanStates,
			int spanCount,
			int spanIdx,
			Object[] palOwner,
			BlockState[] palKeys,
			int[] palIds,
			long[] palTargetMask
	);

	/**
	 * Writes {@code replacement} at {@code (lx, ly, lz)} directly into bit storage using the same
	 * per-section palette-ID cache as {@link #freeterraforged$replaceColumnSpans}, bypassing
	 * repeated palette scans and old-state decodes on non-fast-path plain rock replacements.
	 */
	void freeterraforged$setUncheckedCached(
			int lx,
			int ly,
			int lz,
			BlockState expected,
			BlockState replacement,
			Object[] palOwner,
			BlockState[] palKeys,
			int[] palIds
	);

	/**
	 * Scans downward from {@code lyTop} down to {@code lyBottom} at {@code (lx, lz)} for the
	 * highest block that is air or contains a fluid. Returns that local Y {@code [0..15]}, or
	 * {@code -1} if all blocks in the slice are solid non-fluid (O(1) skip when the section's
	 * palette contains neither air nor fluids).
	 */
	int freeterraforged$findAirOrFluidLy(int lx, int lz, int lyTop, int lyBottom, BlockState stone);

	/**
	 * Returns the sole entry if this container's palette currently holds exactly one value
	 * (uniform section), or {@code null} otherwise.
	 */
	Object freeterraforged$getSingleValue();
}
