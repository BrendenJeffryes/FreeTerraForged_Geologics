package etcodehome.freeterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import etcodehome.freeterraforged.world.worldgen.IPalettedContainerBulk;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;

@Mixin(PalettedContainer.class)
abstract class MixinPalettedContainer<T> implements IPalettedContainerBulk {
	@Shadow
	private volatile PalettedContainer.Data<T> data;

	@Unique
	@SuppressWarnings("unchecked")
	private static <T> int freeterraforged$findPaletteId(Palette<T> palette, T target) {
		int size = palette.getSize();
		for (int i = 0; i < size; i++) {
			if (palette.valueFor(i) == target) {
				return i;
			}
		}
		return -1;
	}

	@Override
	@SuppressWarnings("unchecked")
	public int freeterraforged$fillCell4x8x4Stone(int lx0, int ly0, int lz0, BlockState stone, BlockState air) {
		PalettedContainer.Data<T> d = this.data;
		BitStorage storage = d.storage();
		Palette<T> palette = d.palette();
		// SingleValuePalette already filled with stone -> 0 new non-empty blocks in O(1)
		if (storage.getBits() == 0 && palette.valueFor(0) == stone) {
			return 0;
		}
		int stoneId = palette.idFor((T) stone);
		// idFor may trigger onResize and replace this.data
		d = this.data;
		storage = d.storage();
		palette = d.palette();
		// SingleValuePalette already pure stone -> 0 added in O(1)
		if (storage.getBits() == 0 && palette.valueFor(0) == stone) {
			return 0;
		}
		// Only take direct bulk write when palette has strictly {air, stone} (atomic, zero partial-write risk)
		if (palette.getSize() != 2) {
			return -1;
		}
		int airId = palette.valueFor(0) == air ? 0 : (palette.valueFor(1) == air ? 1 : -1);
		if (airId < 0 || airId == stoneId) {
			return -1;
		}
		int added = 0;
		for (int ly = ly0; ly < ly0 + 8; ly++) {
			int yBase = ly << 8;
			for (int lz = lz0; lz < lz0 + 4; lz++) {
				int idx = yBase | (lz << 4) | lx0;
				for (int dx = 0; dx < 4; dx++, idx++) {
					if (storage.getAndSet(idx, stoneId) == airId) {
						added++;
					}
				}
			}
		}
		return added;
	}

	@Override
	@SuppressWarnings("unchecked")
	public void freeterraforged$replaceColumnSpan(int lx, int lz, int lyTop, int lyBottom, BlockState expected, BlockState replacement) {
		PalettedContainer.Data<T> d = this.data;
		Palette<T> palette = d.palette();
		BitStorage storage = d.storage();
		if (storage.getBits() == 0) {
			if (palette.valueFor(0) != expected) {
				return;
			}
			int replId = palette.idFor((T) replacement);
			d = this.data;
			palette = d.palette();
			storage = d.storage();
			int expId = freeterraforged$findPaletteId(palette, (T) expected);
			if (expId < 0) {
				return;
			}
			int xz = (lz << 4) | lx;
			for (int ly = lyTop; ly >= lyBottom; ly--) {
				int idx = (ly << 8) | xz;
				if (storage.get(idx) == expId) {
					storage.set(idx, replId);
				}
			}
			return;
		}
		int expId = freeterraforged$findPaletteId(palette, (T) expected);
		if (expId < 0) {
			return;
		}
		int replId = palette.idFor((T) replacement);
		if (this.data != d) {
			d = this.data;
			palette = d.palette();
			storage = d.storage();
			expId = freeterraforged$findPaletteId(palette, (T) expected);
			if (expId < 0) {
				return;
			}
		}
		int xz = (lz << 4) | lx;
		for (int ly = lyTop; ly >= lyBottom; ly--) {
			int idx = (ly << 8) | xz;
			if (storage.get(idx) == expId) {
				storage.set(idx, replId);
			}
		}
	}

	@Unique
	private static long[] freeterraforged$raw4Bit(BitStorage storage) {
		if (storage instanceof SimpleBitStorage && storage.getBits() == 4 && storage.getSize() == 4096) {
			long[] raw = storage.getRaw();
			if (raw.length == 256) {
				return raw;
			}
		}
		return null;
	}

	@Override
	@SuppressWarnings("unchecked")
	public int freeterraforged$replaceColumnSpans(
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
	) {
		PalettedContainer.Data<T> d = this.data;
		Palette<T> palette = d.palette();
		BitStorage storage = d.storage();
		int expId;
		int cacheSize;
		if (palOwner[0] == d) {
			expId = palIds[8];
			if (expId < 0) {
				return spanIdx;
			}
			cacheSize = palIds[9];
		} else {
			if (storage.getBits() == 0) {
				expId = palette.valueFor(0) == expected ? 0 : -1;
			} else {
				expId = freeterraforged$findPaletteId(palette, (T) expected);
			}
			palOwner[0] = d;
			palIds[8] = expId;
			palIds[9] = 0;
			cacheSize = 0;
			if (expId < 0) {
				return spanIdx;
			}
		}
		int xz = (lz << 4) | lx;
		long[] raw4 = freeterraforged$raw4Bit(storage);
		int bitShift = lx << 2;
		long clearMask = ~(0xFL << bitShift);
		int i = spanIdx;
		while (i < spanCount) {
			int sTop = spanTopY[i];
			if (sTop < secBottom) {
				break;
			}
			int sBot = spanBottomY[i];
			BlockState repl = spanStates[i];
			if (repl == null) {
				repl = fallbackState;
			}
			if (repl != null && repl != expected) {
				int lyTop = Math.min(sTop, secTop) - secBaseY;
				int lyBot = Math.max(sBot, secBottom) - secBaseY;
				int replId = -1;
				for (int c = 0; c < cacheSize; c++) {
					if (palKeys[c] == repl) {
						replId = palIds[c];
						break;
					}
				}
				if (replId < 0) {
					boolean anyExpected = false;
					if (raw4 != null) {
						long expLong = expId;
						for (int ly = lyTop; ly >= lyBot; ly--) {
							if (((raw4[(ly << 4) | lz] >>> bitShift) & 0xFL) == expLong) {
								anyExpected = true;
								break;
							}
						}
					} else if (storage.getBits() == 0) {
						anyExpected = true;
					} else {
						for (int ly = lyTop; ly >= lyBot; ly--) {
							if (storage.get((ly << 8) | xz) == expId) {
								anyExpected = true;
								break;
							}
						}
					}
					if (!anyExpected) {
						if (sBot < secBottom) {
							break;
						}
						i++;
						continue;
					}
					replId = palette.idFor((T) repl);
					if (this.data != d) {
						d = this.data;
						palette = d.palette();
						storage = d.storage();
						expId = freeterraforged$findPaletteId(palette, (T) expected);
						palOwner[0] = d;
						palIds[8] = expId;
						cacheSize = 0;
						if (expId < 0) {
							palIds[9] = 0;
							return i;
						}
						raw4 = freeterraforged$raw4Bit(storage);
					}
					if (cacheSize < 8) {
						palKeys[cacheSize] = repl;
						palIds[cacheSize] = replId;
						cacheSize++;
					} else {
						palKeys[7] = repl;
						palIds[7] = replId;
					}
					palIds[9] = cacheSize;
				}
				if (raw4 != null) {
					long expLong = expId;
					long replShifted = ((long) replId) << bitShift;
					for (int ly = lyTop; ly >= lyBot; ly--) {
						int wi = (ly << 4) | lz;
						long w = raw4[wi];
						if (((w >>> bitShift) & 0xFL) == expLong) {
							raw4[wi] = (w & clearMask) | replShifted;
						}
					}
				} else {
					for (int ly = lyTop; ly >= lyBot; ly--) {
						int idx = (ly << 8) | xz;
						if (storage.get(idx) == expId) {
							storage.set(idx, replId);
						}
					}
				}
			}
			if (sBot < secBottom) {
				break;
			}
			i++;
		}
		return i;
	}

	@Override
	@SuppressWarnings("unchecked")
	public void freeterraforged$setUncheckedCached(
			int lx,
			int ly,
			int lz,
			BlockState expected,
			BlockState replacement,
			Object[] palOwner,
			BlockState[] palKeys,
			int[] palIds
	) {
		PalettedContainer.Data<T> d = this.data;
		Palette<T> palette = d.palette();
		BitStorage storage = d.storage();
		int cacheSize;
		if (palOwner[0] == d) {
			cacheSize = palIds[9];
		} else {
			int expId = storage.getBits() == 0
					? (palette.valueFor(0) == expected ? 0 : -1)
					: freeterraforged$findPaletteId(palette, (T) expected);
			palOwner[0] = d;
			palIds[8] = expId;
			palIds[9] = 0;
			cacheSize = 0;
		}
		int replId = -1;
		for (int c = 0; c < cacheSize; c++) {
			if (palKeys[c] == replacement) {
				replId = palIds[c];
				break;
			}
		}
		if (replId < 0) {
			replId = palette.idFor((T) replacement);
			if (this.data != d) {
				d = this.data;
				palette = d.palette();
				storage = d.storage();
				int expId = freeterraforged$findPaletteId(palette, (T) expected);
				palOwner[0] = d;
				palIds[8] = expId;
				cacheSize = 0;
			}
			if (cacheSize < 8) {
				palKeys[cacheSize] = replacement;
				palIds[cacheSize] = replId;
				cacheSize++;
			} else {
				palKeys[7] = replacement;
				palIds[7] = replId;
			}
			palIds[9] = cacheSize;
		}
		long[] raw4 = freeterraforged$raw4Bit(storage);
		if (raw4 != null) {
			int wi = (ly << 4) | lz;
			int shift = lx << 2;
			raw4[wi] = (raw4[wi] & ~(0xFL << shift)) | (((long) replId) << shift);
		} else {
			storage.set((ly << 8) | (lz << 4) | lx, replId);
		}
	}

	@Override
	@SuppressWarnings("unchecked")
	public int freeterraforged$findAirOrFluidLy(int lx, int lz, int lyTop, int lyBottom, BlockState stone) {
		PalettedContainer.Data<T> d = this.data;
		Palette<T> palette = d.palette();
		BitStorage storage = d.storage();
		int size = palette.getSize();
		// Fast-check small palettes (Linear/SingleValue): if no air and no fluid exists anywhere in the section, skip in O(1)!
		if (size <= 16) {
			boolean anyAirOrFluid = false;
			int stoneId = -1;
			for (int i = 0; i < size; i++) {
				BlockState bs = (BlockState) palette.valueFor(i);
				if (bs == stone) {
					stoneId = i;
				} else if (bs.isAir() || !bs.getFluidState().isEmpty()) {
					anyAirOrFluid = true;
				}
			}
			if (!anyAirOrFluid) {
				return -1;
			}
			if (storage.getBits() == 0) {
				// Entire section is air or fluid -> topmost ly matches immediately
				return lyTop;
			}
			int xz = (lz << 4) | lx;
			for (int ly = lyTop; ly >= lyBottom; ly--) {
				int id = storage.get((ly << 8) | xz);
				if (id == stoneId) {
					continue;
				}
				BlockState bs = (BlockState) palette.valueFor(id);
				if (bs.isAir() || !bs.getFluidState().isEmpty()) {
					return ly;
				}
			}
			return -1;
		}
		int xz = (lz << 4) | lx;
		for (int ly = lyTop; ly >= lyBottom; ly--) {
			BlockState bs = (BlockState) palette.valueFor(storage.get((ly << 8) | xz));
			if (bs != stone && (bs.isAir() || !bs.getFluidState().isEmpty())) {
				return ly;
			}
		}
		return -1;
	}

	@Override
	public Object freeterraforged$getSingleValue() {
		PalettedContainer.Data<T> d = this.data;
		Palette<T> palette = d.palette();
		return palette.getSize() == 1 ? palette.valueFor(0) : null;
	}
}
