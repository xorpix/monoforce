import java.lang.reflect.*;
public class LegacyTest {
    static final int N = 320;
    static int argb(int a, int r, int g, int b) { return (a << 24) | (r << 16) | (g << 8) | b; }
    static int[] canvas() { return new int[N * N]; }                       // fully transparent
    static void rect(int[] px, int x0, int y0, int x1, int y1, int c) { for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) px[y * N + x] = c; }
    static void disc(int[] px, int cx, int cy, int r, int c) { for (int y = 0; y < N; y++) for (int x = 0; x < N; x++) { int dx = x - cx, dy = y - cy; if (dx*dx + dy*dy <= r*r) px[y*N+x] = c; } }
    static void plate(int[] px, int c) { rect(px, 8, 8, N - 8, N - 8, c); }   // rounded-ish plate, transparent margin
    static Method A; static Field FA, FK, FS;
    static void run(String name, int[] px, int[][] probes) throws Exception {
        Object g = A.invoke(null, px, N);
        String skip = (String) FS.get(g), kind = (String) FK.get(g);
        StringBuilder sb = new StringBuilder(String.format("%-34s %-11s", name, skip != null ? skip : kind));
        if (skip == null) { int[] al = (int[]) FA.get(g); for (int[] pr : probes) sb.append(String.format(" %s=%3d", (char) pr[2], al[pr[1] * N + pr[0]])); }
        System.out.println(sb);
    }
    public static void main(String[] x) throws Exception {
        Class<?> c = Class.forName("dev.monoforce.LegacyWrapper"), gc = Class.forName("dev.monoforce.LegacyWrapper$Glyph");
        A = c.getDeclaredMethod("analyze", int[].class, int.class); A.setAccessible(true);
        FA = gc.getDeclaredField("alpha"); FK = gc.getDeclaredField("kind"); FS = gc.getDeclaredField("skip");
        for (Field f : new Field[]{FA, FK, FS}) f.setAccessible(true);
        int[][] probe = {{160,160,'L'}, {30,30,'P'}, {2,2,'C'}};  // L=logo centre, P=plate area, C=transparent corner
        int[] p;
        p = canvas(); plate(p, argb(255,250,250,250)); disc(p,160,160,60,argb(255,20,60,170)); disc(p,160,160,20,argb(255,220,30,40));
        run("Domino's: white plate, dark logo", p, probe);
        p = canvas(); plate(p, argb(255,40,110,220)); rect(p,110,120,210,200,argb(255,255,255,255));
        run("Live Translator: blue plate, white", p, probe);
        p = canvas(); plate(p, argb(255,250,250,250)); rect(p,70,140,250,180,argb(255,220,40,40));
        run("izi.TRAVEL: white plate, red text", p, new int[][]{{160,160,'L'},{30,30,'P'},{2,2,'C'}});
        p = canvas(); plate(p, argb(255,250,250,250)); disc(p,160,160,90,argb(255,235,215,40)); disc(p,130,140,12,argb(255,0,0,0)); disc(p,190,140,12,argb(255,0,0,0));
        run("Smiley: white plate, yellow+black", p, new int[][]{{130,140,'E'},{160,200,'Y'},{30,30,'P'}});
        p = canvas(); disc(p,160,160,90,argb(255,0,0,0));
        run("black logo on transparent", p, probe);
        p = canvas(); disc(p,160,160,90,argb(255,255,255,255));
        run("white logo on transparent", p, probe);
        p = canvas(); disc(p,160,160,90,argb(255,230,50,50)); disc(p,160,160,40,argb(255,50,200,60));
        run("multicolour logo on transparent", p, probe);
        p = canvas(); plate(p, argb(255,200,200,200)); disc(p,160,160,60,argb(255,180,180,180));
        run("low-contrast plate", p, probe);
        p = canvas(); plate(p, argb(255,20,30,60)); disc(p,160,160,140,argb(255,240,240,240));
        run("logo almost fills the plate", p, probe);
        java.util.Random r = new java.util.Random(1); p = canvas(); for (int i = 0; i < N*N; i++) { int v = r.nextInt(256); p[i] = argb(255, v, (v*7)%256, 255-v); }
        run("full-bleed photo-like noise", p, probe);
        p = canvas(); plate(p, argb(255,250,250,250)); rect(p,40,130,150,190,argb(255,220,30,40)); rect(p,170,130,280,190,argb(255,20,50,150));
        run("NOR-WAY: red + blue words", p, new int[][]{{95,160,'R'},{225,160,'B'},{30,30,'P'}});
        p = canvas(); plate(p, argb(255,250,250,250)); rect(p,100,60,220,260,argb(255,20,60,170)); disc(p,160,110,18,argb(255,220,30,40));
        run("Domino tile with enclosed dot", p, new int[][]{{160,110,'D'},{160,200,'T'},{30,30,'P'}});
        // 0.2.2: plates that stop short of the canvas
        p = canvas(); rect(p, 40, 40, 280, 280, argb(255,15,15,15)); rect(p, 100, 140, 220, 180, argb(255,250,250,250));
        run("padded black square, white logo", p, new int[][]{{160,160,'L'},{60,60,'P'},{2,2,'C'}});
        p = canvas(); disc(p,166,166,130,argb(90,0,0,0)); disc(p,160,160,130,argb(255,30,80,200)); rect(p,110,130,210,190,argb(255,255,255,255));
        run("round icon + shadow, white logo", p, new int[][]{{160,160,'L'},{160,60,'P'},{285,285,'S'}});
        p = canvas(); disc(p,166,166,130,argb(90,0,0,0)); disc(p,160,160,130,argb(255,30,80,200));
        run("round icon + shadow, no detail", p, new int[][]{{160,160,'L'},{285,285,'S'},{2,2,'C'}});
        p = canvas(); rect(p, 60, 60, 260, 260, argb(255,240,240,240)); rect(p, 90, 150, 230, 170, argb(255,240,180,40));
        run("padded white square, yellow bar", p, new int[][]{{160,160,'L'},{80,80,'P'},{2,2,'C'}});
        run("empty (fully transparent)", canvas(), probe);
    }
}
