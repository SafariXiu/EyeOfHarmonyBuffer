package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/** Open-X tile: prescribe parent normal velocities, then solve the physical column constraint. */
public final class OpenXMACBridge {
    private OpenXMACBridge() {}

    /** S0.1 诊断：最近一次桥接实际用到的有限值个数（西/东）。 */
    public static int LAST_W_FACES_CNT = 0, LAST_E_FACES_CNT = 0;

    private static void donor(OceanState st, OceanParent parent, double x, int j, int k, boolean east) {
        OceanGrid g = st.grid;
        int index = ((east ? g.ny : 0) + j)*g.nz + k;
        double t = parent.temperatureK(x,g.zOf(j),k), s = parent.salinityPsu(x,g.zOf(j),k);
        if (!(t > 0 && s >= 0 && Double.isFinite(t) && Double.isFinite(s)))
            throw new IllegalStateException("missing inflow tracer j="+j+" k="+k+" east="+east);
        st.inflowTemperature[index] = t;
        st.inflowSalinity[index] = s;
    }

    public static double project(OceanGrid g, OceanState st, OceanParent parent,
                                 int maxIter, double tol) {
        return project(g, st, parent, maxIter, tol, true);
    }

    static double project(OceanGrid g, OceanState st, OceanParent parent, int maxIter, double tol, boolean rebuild) {
        if (g.zSeam) throw new IllegalArgumentException("expected regional tile");
        if (rebuild) VelocityProjection.v2FaceFromCells(g, st);
        st.westBoundary = new double[g.ny * g.nz];
        st.inflowTemperature = new double[2*g.ny*g.nz];
        st.inflowSalinity = new double[2*g.ny*g.nz];
        int east = g.nx - 1;
        LAST_W_FACES_CNT = LAST_E_FACES_CNT = 0;
        for (int j=1; j<g.ny-1; j++) for (int k=0; k<g.nz; k++) {
            int q = st.idx(east,j,k);
            st.uF[q] = 0;
            if (parent == null) continue;
            if (g.isWet(0,j,k)) {
                double x = g.xOf(0)-0.5*g.dx;
                double u = parent.uMs(x, g.zOf(j), k);
                if (Double.isFinite(u)) { st.westBoundary[j*g.nz+k]=u; LAST_W_FACES_CNT++; }
                if (Double.isFinite(u) && u>0) donor(st,parent,x,j,k,false);
            }
            if (g.isWet(east,j,k)) {
                double x = g.xOf(east)+0.5*g.dx;
                double u = parent.uMs(x, g.zOf(j), k);
                if (Double.isFinite(u)) { st.uF[q]=u; LAST_E_FACES_CNT++; }
                if (Double.isFinite(u) && u<0) donor(st,parent,x,j,k,true);
            }
        }
        VelocityProjection.projectColumns(g, st, maxIter, false);
        if (!(VelocityProjection.LAST_DIV_AFTER <= tol)) throw new IllegalStateException("open face divergence");
        return VelocityProjection.LAST_DIV_AFTER;
    }
}
