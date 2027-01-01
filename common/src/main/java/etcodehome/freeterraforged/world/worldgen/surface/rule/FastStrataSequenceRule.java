package etcodehome.freeterraforged.world.worldgen.surface.rule;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.SurfaceRules;
import etcodehome.freeterraforged.world.worldgen.IPalettedContainerBulk;
import etcodehome.freeterraforged.world.worldgen.perf.WorldgenPerfTracker;
import etcodehome.freeterraforged.world.worldgen.surface.ISurfaceContext;

/**
 * High-performance surface rule evaluator that short-circuits evaluation when deep underground.
 *
 * <p>In FreeTerraForged, {@link StrataRule} may be placed at the end of the surface rules sequence
 * to generate realistic rock layers (granite, diorite, andesite) throughout underground stone.
 * In mountains and highlands (Y up to 350+), every column contains hundreds of blocks of solid rock.
 * Without this fast-path, every single underground block evaluates dozens of surface and biome conditions
 * (grass, snow, calcite, water, cave features) only for all of them to fail and fall through to StrataRule
 * or return null.
 *
 * <p>When well below the surface ({@code stoneDepthAbove > 30}), well above caves ({@code stoneDepthBelow > 20}),
 * and above deepslate ({@code y > 8}), surface rules never match in any non-badlands biome. This wrapper
 * bypasses the entire base surface rule tree and delegates directly to StrataRule (or returns null if no strata),
 * saving tens of millions of redundant condition evaluations per benchmark run.
 */
public class FastStrataSequenceRule implements SurfaceRules.SurfaceRule {
	private final SurfaceRules.Context context;
	private final SurfaceRules.RuleSource unprunedBaseSource;
	private final @Nullable BiomeSurfaceRulePruner biomePruner;
	private final @Nullable SurfaceRules.SurfaceRule strata;
	private final boolean geologyMode;
	private final boolean oreCompatibleOnly;
	private final int minBedrockY;
	private final @Nullable WorldgenPerfTracker.ThreadStats perfStats;
	private @Nullable SurfaceRules.SurfaceRule fallbackBaseRule;
	private final Map<Holder<Biome>, SurfaceRules.SurfaceRule> compiledBiomeRules = new IdentityHashMap<>(8);
	private long lastCheckedXZ = Long.MIN_VALUE;
	private int lastCheckedY = Integer.MIN_VALUE;
	private boolean isBadlands;
	private @Nullable Supplier<Holder<Biome>> lastBiomeSupplier;
	private @Nullable Holder<Biome> lastBiome;
	private @Nullable SurfaceRules.SurfaceRule lastCompiledBase;
	private @Nullable ChunkBiomeLookup chunkBiomeLookup;
	private long lastResolvedUpdateXZ = Long.MIN_VALUE;
	private int lastResolvedX = Integer.MIN_VALUE;
	private int lastResolvedY = Integer.MIN_VALUE;
	private int lastResolvedZ = Integer.MIN_VALUE;
	private @Nullable Supplier<Holder<Biome>> lastResolvedSup;
	private @Nullable Holder<Biome> lastResolvedBiome;

	public FastStrataSequenceRule(
			SurfaceRules.Context context,
			SurfaceRules.SurfaceRule base,
			@Nullable SurfaceRules.SurfaceRule strata
	) {
		this(context, base, strata, false, false);
	}

	private FastStrataSequenceRule(
			SurfaceRules.Context context,
			SurfaceRules.SurfaceRule base,
			@Nullable SurfaceRules.SurfaceRule strata,
			boolean geologyMode,
			boolean oreCompatibleOnly
	) {
		this.context = context;
		this.unprunedBaseSource = null;
		this.biomePruner = null;
		this.fallbackBaseRule = base;
		this.strata = strata;
		this.geologyMode = geologyMode;
		this.oreCompatibleOnly = oreCompatibleOnly;
		this.minBedrockY = (context.context != null ? context.context.getMinGenY() : (context.chunk != null ? context.chunk.getMinBuildHeight() : -64)) + 5;
		this.perfStats = WorldgenPerfTracker.ACTIVE ? WorldgenPerfTracker.stats() : null;
	}

	private FastStrataSequenceRule(
			SurfaceRules.Context context,
			SurfaceRules.RuleSource unprunedBaseSource,
			BiomeSurfaceRulePruner biomePruner,
			@Nullable SurfaceRules.SurfaceRule strata,
			boolean geologyMode,
			boolean oreCompatibleOnly
	) {
		this.context = context;
		this.unprunedBaseSource = unprunedBaseSource;
		this.biomePruner = biomePruner;
		this.strata = strata;
		this.geologyMode = geologyMode;
		this.oreCompatibleOnly = oreCompatibleOnly;
		this.minBedrockY = (context.context != null ? context.context.getMinGenY() : (context.chunk != null ? context.chunk.getMinBuildHeight() : -64)) + 5;
		this.perfStats = WorldgenPerfTracker.ACTIVE ? WorldgenPerfTracker.stats() : null;
	}

	@Nullable
	public StrataRule.SpanApplier strataSpanApplier() {
		return this.strata instanceof StrataRule.SpanApplier applier ? applier : null;
	}

	/**
	 * Returns true when the deep underground deepslate zone ({@code y <= 0}) must preserve
	 * {@code Blocks.DEEPSLATE} instead of delegating to strata (structured geology with
	 * {@code oreCompatibleStoneOnly=true}).
	 */
	public boolean preserveDeepslateInFastPath() {
		return this.geologyMode && this.oreCompatibleOnly;
	}

	/**
	 * Returns true when full-palette structured geology replaces both {@code Blocks.STONE} and
	 * {@code Blocks.DEEPSLATE}, making the vanilla {@code Y=1..8} deepslate gradient transition
	 * a no-op deep underground so {@code applySpan} can cover the entire solid column in one pass.
	 */
	public boolean replacesDeepslateInFastPath() {
		return this.geologyMode && !this.oreCompatibleOnly;
	}

	/**
	 * Attaches chunk-local biome metadata for {@code SurfaceSystem.buildSurface} so vertical scans
	 * can prove when all 8 surrounding Voronoi biome quarts match without recomputing
	 * {@code BiomeManager.getFiddledDistance} on every Y level.
	 */
	public void attachChunkBiomes(ChunkAccess chunk, BiomeManager biomeManager) {
		if (chunk == null || biomeManager == null) {
			return;
		}
		if (this.chunkBiomeLookup != null && this.chunkBiomeLookup.matches(chunk, biomeManager)) {
			return;
		}
		this.chunkBiomeLookup = new ChunkBiomeLookup(chunk, biomeManager);
	}

	/**
	 * Resolves the exact biome at {@code (x, y, z)} using the attached chunk quart cache when
	 * available, falling back to {@code biomeSup} (or {@code fallback}) on biome boundaries.
	 */
	public @Nullable Holder<Biome> resolveBiomeAt(
			int x,
			int y,
			int z,
			@Nullable Supplier<Holder<Biome>> biomeSup,
			@Nullable Holder<Biome> fallback
	) {
		if (biomeSup == null) {
			return fallback;
		}
		return this.resolveBiome(x, y, z, biomeSup);
	}

	private @Nullable Holder<Biome> resolveBiome(int x, int y, int z, Supplier<Holder<Biome>> biomeSup) {
		long updateXZ = this.context.lastUpdateXZ;
		if (this.lastResolvedUpdateXZ == updateXZ && this.lastResolvedY == y
				&& this.lastResolvedX == x && this.lastResolvedZ == z
				&& this.lastResolvedSup == biomeSup) {
			return this.lastResolvedBiome;
		}
		Holder<Biome> biome = this.chunkBiomeLookup != null
				? this.chunkBiomeLookup.getUniformBiome(x, y, z)
				: null;
		if (biome == null) {
			biome = biomeSup.get();
		}
		this.lastResolvedUpdateXZ = updateXZ;
		this.lastResolvedX = x;
		this.lastResolvedY = y;
		this.lastResolvedZ = z;
		this.lastResolvedSup = biomeSup;
		this.lastResolvedBiome = biome;
		return biome;
	}

	@Override
	public BlockState tryApply(int x, int y, int z) {
		Supplier<Holder<Biome>> biomeSup = this.context.biome;
		Holder<Biome> resolvedBiome = null;
		long updateXZ = this.context.lastUpdateXZ;
		if (this.lastCheckedXZ != updateXZ) {
			this.lastCheckedXZ = updateXZ;
			if (biomeSup != null) {
				resolvedBiome = this.resolveBiome(x, y, z, biomeSup);
				this.lastCheckedY = y;
				this.lastBiomeSupplier = biomeSup;
				if (resolvedBiome != this.lastBiome) {
					this.lastBiome = resolvedBiome;
					this.lastCompiledBase = null;
				}
			}
			this.isBadlands = resolvedBiome != null && resolvedBiome.is(BiomeTags.IS_BADLANDS);
		}

		// Fast-path for underground solid rock (deepslate below Y=0, stone above Y=8):
		if (((Object) this.context) instanceof ISurfaceContext sc) {
			int depthAbove = sc.freeterraforged$getStoneDepthAbove();
			int depthBelow = sc.freeterraforged$getStoneDepthBelow();

			// Deepslate zone (below Y=0 down to bedrock boundary Y=-58):
			// Even in Badlands biomes, terracotta bands never extend below Y=0 (vanilla SurfaceRuleData
			// gates all badlands terracotta above Y=60/abovePreliminarySurface). Use depthAbove > 20 in
			// badlands (and > 10 elsewhere) with depthBelow > 4 to protect cave floors and ceilings.
			int minDeepslateDepthAbove = this.isBadlands ? 20 : 10;
			if (y <= 0 && y > this.minBedrockY && depthAbove > minDeepslateDepthAbove && (depthBelow <= 0 || depthBelow > 4)) {
				if (this.perfStats != null) {
					this.perfStats.strataFastPathHits++;
				}
				if (this.strata != null && !this.preserveDeepslateInFastPath()) {
					BlockState strataState = this.strata.tryApply(x, y, z);
					if (strataState != null) {
						return strataState;
					}
				}
				return Blocks.DEEPSLATE.defaultBlockState();
			}

			// Stone & Strata zone (above deepslate transition Y > 8, non-badlands):
			// Use minDepthAbove = 20 to guarantee all vanilla and modded surface materials (sand, sandstone dunes,
			// gravel beaches, coarse dirt, mud, rooted dirt, and cave floors) are fully resolved before short-circuiting.
			// Ceilings check depthBelow > 4 to protect hanging ceiling formations.
			// Note: As above, depthBelow <= 0 indicates solid stone extending to bedrock without any cave below.
			int minDepthAbove = 20;
			if (!this.isBadlands && (y > 8 || (this.replacesDeepslateInFastPath() && y > this.minBedrockY))
					&& depthAbove > minDepthAbove && (depthBelow <= 0 || depthBelow > 4)) {
				if (this.perfStats != null) {
					this.perfStats.strataFastPathHits++;
				}
				return this.strata != null ? this.strata.tryApply(x, y, z) : null;
			}
		}

		if (this.perfStats != null) {
			this.perfStats.strataBaseCalls++;
		}
		SurfaceRules.SurfaceRule baseRule = this.resolveBaseRule(biomeSup, resolvedBiome, x, y, z);
		BlockState state = baseRule.tryApply(x, y, z);
		if (this.geologyMode) {
			if (state != null && !state.is(Blocks.STONE)
					&& (this.oreCompatibleOnly || (!state.is(Blocks.DEEPSLATE) && !GeologicalSurfaceRules.isBadlandsBand(state)))) {
				return state;
			}
			BlockState rock = this.strata != null ? this.strata.tryApply(x, y, z) : null;
			return rock == null ? state : rock;
		}
		if (state != null) {
			return state;
		}
		return this.strata != null ? this.strata.tryApply(x, y, z) : null;
	}

	private SurfaceRules.SurfaceRule resolveBaseRule(
			@Nullable Supplier<Holder<Biome>> biomeSup,
			@Nullable Holder<Biome> alreadyResolved,
			int x,
			int y,
			int z
	) {
		if (this.biomePruner == null || biomeSup == null) {
			if (this.fallbackBaseRule == null && this.unprunedBaseSource != null) {
				this.fallbackBaseRule = this.unprunedBaseSource.apply(this.context);
			}
			return this.fallbackBaseRule;
		}
		// Must check y in addition to biomeSup identity: surface loops that reuse a single
		// mutable Supplier across Y levels (e.g. WGA/C2ME) change Y without changing biomeSup.
		if (this.lastCheckedY == y && biomeSup == this.lastBiomeSupplier && this.lastCompiledBase != null) {
			return this.lastCompiledBase;
		}
		Holder<Biome> biome = alreadyResolved != null ? alreadyResolved : this.resolveBiome(x, y, z, biomeSup);
		this.lastCheckedY = y;
		this.lastBiomeSupplier = biomeSup;
		if (biome == null) {
			if (this.fallbackBaseRule == null) {
				this.fallbackBaseRule = this.unprunedBaseSource.apply(this.context);
			}
			return this.fallbackBaseRule;
		}
		if (biome == this.lastBiome && this.lastCompiledBase != null) {
			return this.lastCompiledBase;
		}
		SurfaceRules.SurfaceRule compiled = this.compiledBiomeRules.get(biome);
		if (compiled == null) {
			compiled = this.biomePruner.forBiome(biome).apply(this.context);
			this.compiledBiomeRules.put(biome, compiled);
		}
		this.lastBiome = biome;
		this.lastCompiledBase = compiled;
		if (!this.isBadlands && biome.is(BiomeTags.IS_BADLANDS)) {
			this.isBadlands = true;
		}
		return compiled;
	}

	/**
	 * Exact Voronoi short-circuit for {@link BiomeManager#getBiome}: if all 8 surrounding noise
	 * biome quarts {@code [(x-2)>>2 .. +1] x [(y-2)>>2 .. +1] x [(z-2)>>2 .. +1]} hold the same
	 * {@link Holder}, returns it directly without evaluating {@code getFiddledDistance}; otherwise
	 * returns {@code null} so the caller falls back to {@code BiomeManager.getBiome}.
	 */
	private static final class ChunkBiomeLookup {
		private static final Object MIXED = new Object();

		private final ChunkAccess chunk;
		private final BiomeManager biomeManager;
		private final LevelChunkSection[] sections;
		private final int chunkX;
		private final int chunkZ;
		private final int minSection;
		private final int sectionCount;
		private final int minQuartX;
		private final int minQuartZ;
		private final int minQuartY;
		private final int maxQuartY;
		private final Holder<Biome>[] sectionSingleBiome;
		private byte @Nullable [] quadTag;
		private Object @Nullable [] quadVal;

		@SuppressWarnings("unchecked")
		ChunkBiomeLookup(ChunkAccess chunk, BiomeManager biomeManager) {
			this.chunk = chunk;
			this.biomeManager = biomeManager;
			this.sections = chunk.getSections();
			var pos = chunk.getPos();
			this.chunkX = pos.x;
			this.chunkZ = pos.z;
			this.minSection = chunk.getMinSection();
			this.sectionCount = this.sections.length;
			this.minQuartX = this.chunkX << 2;
			this.minQuartZ = this.chunkZ << 2;
			this.minQuartY = this.minSection << 2;
			this.maxQuartY = ((this.minSection + this.sectionCount) << 2) - 1;
			this.sectionSingleBiome = new Holder[this.sectionCount];
			for (int i = 0; i < this.sectionCount; i++) {
				PalettedContainerRO<Holder<Biome>> biomes = this.sections[i].getBiomes();
				if (biomes instanceof IPalettedContainerBulk bulk) {
					Object single = bulk.freeterraforged$getSingleValue();
					if (single instanceof Holder<?> holder) {
						this.sectionSingleBiome[i] = (Holder<Biome>) holder;
					}
				}
			}
		}

		boolean matches(ChunkAccess chunk, BiomeManager biomeManager) {
			return this.chunk == chunk && this.biomeManager == biomeManager;
		}

		@Nullable
		@SuppressWarnings("unchecked")
		Holder<Biome> getUniformBiome(int x, int y, int z) {
			if ((x >> 4) != this.chunkX || (z >> 4) != this.chunkZ || this.sectionCount == 0) {
				return null;
			}
			int qy0 = (y - 2) >> 2;
			int qy1 = qy0 + 1;
			int cqy0 = qy0 < this.minQuartY ? this.minQuartY : (qy0 > this.maxQuartY ? this.maxQuartY : qy0);
			int cqy1 = qy1 < this.minQuartY ? this.minQuartY : (qy1 > this.maxQuartY ? this.maxQuartY : qy1);

			int lx = x & 15;
			int lz = z & 15;
			if (lx >= 2 && lx <= 13 && lz >= 2 && lz <= 13) {
				int sec0 = (cqy0 >> 2) - this.minSection;
				int sec1 = (cqy1 >> 2) - this.minSection;
				Holder<Biome> b0 = this.sectionSingleBiome[sec0];
				if (b0 != null && (sec0 == sec1 || this.sectionSingleBiome[sec1] == b0)) {
					return b0;
				}
			}

			int qx0Local = ((x - 2) >> 2) - this.minQuartX; // [-1..3]
			int qz0Local = ((z - 2) >> 2) - this.minQuartZ; // [-1..3]
			int px = qx0Local + 1; // [0..4]
			int pz = qz0Local + 1; // [0..4]
			Object v0 = this.quadUniform(px, pz, qx0Local, qz0Local, cqy0);
			if (v0 == MIXED) {
				return null;
			}
			if (cqy1 != cqy0) {
				Object v1 = this.quadUniform(px, pz, qx0Local, qz0Local, cqy1);
				if (v1 != v0) {
					return null;
				}
			}
			return (Holder<Biome>) v0;
		}

		private Object quadUniform(int px, int pz, int qx0Local, int qz0Local, int cqy) {
			byte[] tags = this.quadTag;
			Object[] vals = this.quadVal;
			if (tags == null) {
				int size = (this.sectionCount << 2) * 5;
				tags = this.quadTag = new byte[size];
				vals = this.quadVal = new Object[size];
			}
			int slot = (cqy - this.minQuartY) * 5 + pz;
			byte tag = (byte) (px + 1);
			if (tags[slot] == tag) {
				return vals[slot];
			}
			Holder<Biome> b00 = this.noiseBiome(qx0Local, cqy, qz0Local);
			Object result;
			if (b00 == null
					|| this.noiseBiome(qx0Local + 1, cqy, qz0Local) != b00
					|| this.noiseBiome(qx0Local, cqy, qz0Local + 1) != b00
					|| this.noiseBiome(qx0Local + 1, cqy, qz0Local + 1) != b00) {
				result = MIXED;
			} else {
				result = b00;
			}
			tags[slot] = tag;
			vals[slot] = result;
			return result;
		}

		private Holder<Biome> noiseBiome(int qxLocal, int cqy, int qzLocal) {
			if ((qxLocal & ~3) == 0 && (qzLocal & ~3) == 0) {
				int sec = (cqy >> 2) - this.minSection;
				Holder<Biome> single = this.sectionSingleBiome[sec];
				if (single != null) {
					return single;
				}
				return this.sections[sec].getNoiseBiome(qxLocal, cqy & 3, qzLocal);
			}
			return this.biomeManager.getNoiseBiomeAtQuart(this.minQuartX + qxLocal, cqy, this.minQuartZ + qzLocal);
		}
	}

	public static boolean hasStructuredGeology(@Nullable SurfaceRules.RuleSource source) {
		StrataRule strata = findStrataRule(source);
		return strata != null && strata.geology();
	}

	public static SurfaceRules.RuleSource optimize(SurfaceRules.RuleSource root) {
		if (root == null || root instanceof Source) {
			return root;
		}
		StrataRule strata = findStrataRule(root);
		SurfaceRules.RuleSource outerBase = strata != null ? removeStrataRule(root, strata) : root;
		SurfaceRules.RuleSource effectiveBase;
		StrataRule inlineStrata = strata;
		if (strata != null && strata.geology()) {
			if (strata.surface().isPresent()) {
				SurfaceRules.RuleSource innerBase = strata.surface().get();
				effectiveBase = outerBase != null ? SurfaceRules.sequence(outerBase, innerBase) : innerBase;
			} else {
				effectiveBase = outerBase != null ? outerBase : SurfaceRules.sequence();
			}
			// Structured geology runs in the chunk post-pass after SurfaceSystem.buildSurface so
			// GPU surface accelerators (e.g. Worldgen Accelerator) can compile and run the base
			// biome surface rules on the GPU with bit-identical CPU verification.
			inlineStrata = null;
		} else {
			effectiveBase = outerBase != null ? outerBase : SurfaceRules.sequence();
		}
		return new Source(effectiveBase, inlineStrata, new BiomeSurfaceRulePruner(effectiveBase));
	}

	public static StrataRule findStrataRule(SurfaceRules.RuleSource source) {
		if (source == null) {
			return null;
		}
		if (source instanceof StrataRule strata) {
			return strata;
		}
		if (source instanceof AcquiredSurfaceRule acquired) {
			return findStrataRule(acquired.root());
		}
		List<SurfaceRules.RuleSource> children = getChildren(source);
		if (children != null) {
			for (int i = children.size() - 1; i >= 0; i--) {
				StrataRule found = findStrataRule(children.get(i));
				if (found != null) {
					return found;
				}
			}
		}
		return null;
	}

	public static SurfaceRules.RuleSource removeStrataRule(SurfaceRules.RuleSource source, StrataRule target) {
		if (source == null || source == target || source.equals(target)) {
			return null;
		}
		if (source instanceof StrataRule) {
			return source;
		}
		if (source instanceof AcquiredSurfaceRule acquired) {
			SurfaceRules.RuleSource inner = removeStrataRule(acquired.root(), target);
			return inner != null ? new AcquiredSurfaceRule(inner, acquired.sources(), acquired.failures()) : null;
		}
		List<SurfaceRules.RuleSource> children = getChildren(source);
		if (children != null) {
			List<SurfaceRules.RuleSource> filtered = new ArrayList<>(children.size());
			boolean changed = false;
			for (SurfaceRules.RuleSource child : children) {
				SurfaceRules.RuleSource updated = removeStrataRule(child, target);
				if (updated != child) {
					changed = true;
				}
				if (updated != null) {
					filtered.add(updated);
				}
			}
			if (changed) {
				if (filtered.isEmpty()) {
					return null;
				}
				if (filtered.size() == 1) {
					return filtered.get(0);
				}
				return SurfaceRules.sequence(filtered.toArray(new SurfaceRules.RuleSource[0]));
			}
		}
		return source;
	}

	@SuppressWarnings("unchecked")
	public static List<SurfaceRules.RuleSource> getChildren(SurfaceRules.RuleSource source) {
		if (source == null || source instanceof StrataRule) {
			return null;
		}
		Class<?> clazz = source.getClass();
		// 1. If it's a java.lang.Record (SequenceRuleSource is a Record)
		if (clazz.isRecord()) {
			for (RecordComponent rc : clazz.getRecordComponents()) {
				if (List.class.isAssignableFrom(rc.getType())) {
					try {
						Method accessor = rc.getAccessor();
						accessor.setAccessible(true);
						Object val = accessor.invoke(source);
						if (val instanceof List<?> l && isRuleSourceList(rc.getGenericType(), l)) {
							return (List<SurfaceRules.RuleSource>) l;
						}
					} catch (Throwable ignored) {}
				}
			}
		}
		// 2. Try method "sequence()"
		try {
			Method m = clazz.getMethod("sequence");
			m.setAccessible(true);
			Object val = m.invoke(source);
			if (val instanceof List<?> l && isRuleSourceList(m.getGenericReturnType(), l)) {
				return (List<SurfaceRules.RuleSource>) l;
			}
		} catch (Throwable ignored) {}
		// 3. Try declared field "sequence" or any List field
		for (Field f : clazz.getDeclaredFields()) {
			if (List.class.isAssignableFrom(f.getType())) {
				try {
					f.setAccessible(true);
					Object val = f.get(source);
					if (val instanceof List<?> l && isRuleSourceList(f.getGenericType(), l)) {
						return (List<SurfaceRules.RuleSource>) l;
					}
				} catch (Throwable ignored) {}
			}
		}
		return null;
	}

	private static boolean isRuleSourceList(Type genericType, List<?> list) {
		if (genericType instanceof ParameterizedType pt) {
			Type[] args = pt.getActualTypeArguments();
			if (args.length == 1 && args[0] instanceof Class<?> elemClass) {
				return SurfaceRules.RuleSource.class.isAssignableFrom(elemClass);
			}
		}
		if (list.isEmpty()) {
			return false;
		}
		for (Object elem : list) {
			if (!(elem instanceof SurfaceRules.RuleSource)) {
				return false;
			}
		}
		return true;
	}

	public record Source(
			SurfaceRules.RuleSource base,
			@Nullable StrataRule strata,
			@Nullable BiomeSurfaceRulePruner biomePruner
	) implements SurfaceRules.RuleSource {
		public Source(SurfaceRules.RuleSource base, @Nullable StrataRule strata) {
			this(base, strata, null);
		}

		@Override
		public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
			if (this.strata != null && this.strata.geology()) {
				SurfaceRules.SurfaceRule geologyRule = this.strata.createGeologyRule(context);
				boolean oreCompatibleOnly = this.strata.isOreCompatibleOnly(context);
				if (this.biomePruner != null) {
					return new FastStrataSequenceRule(context, this.base, this.biomePruner, geologyRule, true, oreCompatibleOnly);
				}
				SurfaceRules.SurfaceRule baseRule = this.base.apply(context);
				return new FastStrataSequenceRule(context, baseRule, geologyRule, true, oreCompatibleOnly);
			}
			SurfaceRules.SurfaceRule strataRule = this.strata != null ? this.strata.apply(context) : null;
			if (this.biomePruner != null) {
				return new FastStrataSequenceRule(context, this.base, this.biomePruner, strataRule, false, false);
			}
			SurfaceRules.SurfaceRule baseRule = this.base.apply(context);
			return new FastStrataSequenceRule(context, baseRule, strataRule, false, false);
		}

		@Override
		public net.minecraft.util.KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
			return this.base.codec();
		}
	}
}
