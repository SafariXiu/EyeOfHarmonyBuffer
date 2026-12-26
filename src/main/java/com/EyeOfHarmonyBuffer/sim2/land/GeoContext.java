package com.EyeOfHarmonyBuffer.sim2.land;

import com.EyeOfHarmonyBuffer.space.talos.chunk.world.TalosSeed;

/** Immutable seed binding for the legacy, unwrapped metre plane. Not a water or epoch model. */
public final class GeoContext {
    public enum SeedDomain { GAME, LEGACY_EXTENDED }
    public enum Datum { LEGACY_RELATIVE_ZERO }
    public enum WaterSupport { UNRESOLVED }
    public enum Model { LAND_V3 }
    public enum Epoch { UNSPECIFIED_LEGACY }
    public final Model model = Model.LAND_V3;
    public final Epoch epoch = Epoch.UNSPECIFIED_LEGACY;

    /** Coordinate representability only. Does not certify a connected water body or a tile. */
    public static boolean supportsPoint(long xM, long zM) {
        return (int)xM == xM && (int)zM == zM;
    }

    /** Read at a cache boundary, not per terrain point. Legacy settings remain mutable. */
    public static long modelFingerprint() {
        long h = 0x47314C560001L; // legacy V3, metre plane, relative zero, unspecified epoch, schema 1
        return 31*h + LandV3.configStamp();
    }

    public long currentFingerprint() {
        return 31*modelFingerprint() + seed;
    }

    public final long seed;
    public final SeedDomain domain;
    public final Datum datum = Datum.LEGACY_RELATIVE_ZERO;

    private GeoContext(long seed) {
        this.seed = seed;
        domain = seed >= 0 && seed <= Integer.MAX_VALUE ? SeedDomain.GAME : SeedDomain.LEGACY_EXTENDED;
    }

    public static GeoContext fromRaw(long raw) {
        return fromGameSeed(TalosSeed.ofLong(raw));
    }

    public static GeoContext fromGameSeed(int canonical) {
        if (canonical < 0) throw new IllegalArgumentException("expected canonical game seed");
        return forLegacySeed(TalosSeed.widen(canonical));
    }

    // Long-valued callers already chose their seed convention. Never silently fold again.
    public static GeoContext forLegacySeed(long seed) {
        return new GeoContext(seed);
    }

    /** Only for old block consumers that explicitly widened signed test inputs unsigned. */
    public static GeoContext fromLegacyUnsigned(int seed) {
        return seed < 0 ? forLegacySeed(Integer.toUnsignedLong(seed)) : fromGameSeed(seed);
    }

    /** Legacy -h/|grad h| estimate, not the distance to connected water. */
    public double legacyHeightCoastDistanceM(int xM, int zM) {
        return LandV3.coastDist(seed, xM, zM);
    }


    /** Nearest metre, with the old Math.round convention and no narrowing wrap. */
    public static int nearestMetre(double m) {
        if (!Double.isFinite(m)) throw new IllegalArgumentException("nonfinite geographic coordinate");
        long q = Math.round(m);
        if ((int)q != q) throw new IllegalArgumentException("outside legacy integer metre range: " + m);
        return (int)q;
    }

    /** Preserve PlateField tracing and its legacy cell argument for grid consumers. */
    public double elevationM(int xM, int zM, int cellM) {
        return com.EyeOfHarmonyBuffer.sim.litho.PlateField.elevationWithCell(xM, zM, seed, cellM);
    }

    /** Continuous legacy queries retain sub-metre positions; no integer sampling or latitude wrap. */
    private static void requireFinite(double xM, double zM) {
        if (!Double.isFinite(xM) || !Double.isFinite(zM))
            throw new IllegalArgumentException("nonfinite geographic point");
    }

    public double elevationM(double xM, double zM) {
        requireFinite(xM, zM);
        return LandV3.height(seed, xM, zM);
    }

    public boolean landMask(double xM, double zM) {
        requireFinite(xM, zM);
        return LandV3.isLand(seed, xM, zM);
    }

    /** Dimensionless; positive on the legacy land side. */
    public double legacyCoastScore(double xM, double zM) {
        requireFinite(xM, zM);
        return LandV3.coastS(seed, xM, zM);
    }

    /** Local mask-gradient estimate, land positive; not the height-based shore estimate. */
    public double legacyMaskDistanceM(double xM, double zM) {
        requireFinite(xM, zM);
        return LandV3.coastDistM(seed, xM, zM);
    }

    public double elevationM(int xM, int zM) {
        return LandV3.height(seed, xM, zM);
    }

    public boolean landMask(int xM, int zM) {
        return LandV3.isLand(seed, xM, zM);
    }

    /** The legacy mask is not a hydraulic connectivity decision. */
    public static final class Surface {
        public final GeoContext context;
        public final int xM, zM;
        public final double elevationM;
        public final boolean landMask;
        public final WaterSupport water = WaterSupport.UNRESOLVED;

        private Surface(GeoContext context, int xM, int zM) {
            this.context = context;
            this.xM = xM;
            this.zM = zM;
            this.elevationM = context.elevationM(xM, zM);
            this.landMask = context.landMask(xM, zM);
        }
    }

    public Surface surface(long xM, long zM) {
        if (!supportsPoint(xM,zM)) throw new IllegalArgumentException("outside legacy integer metre range");
        return new Surface(this, (int)xM, (int)zM);
    }
}
