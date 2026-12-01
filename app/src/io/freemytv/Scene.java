package io.freemytv;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;

/**
 * Background (aurora) and glass, using the shaders in Shaders. The aurora is drawn into a ¼-scale layer, scaled up,
 * and only redrawn when it moves (advance, up to ~30 times per second); in the frames between steps the GPU just
 * reuses the layer. The glass reads the frosted aurora computed in Frost or, with a recommendation's image as the
 * background, its blurred version (setFrost).
 * If AGSL fails (it shouldn't on Android 13+), it falls back to a gradient and plain translucent glass: the home screen
 * is never left blank.
 * Without AGSL (Android 8 to 12) the glass over a photo is still glass: the photo's blurred copy (the same `int[]` the
 * shaders would read, box-averaged into a small bitmap that bilinear filtering spreads into a blur) is drawn through
 * the rounded shape, mapped to the screen so it shows what is really behind it, then the tint, the rim and a sheen
 * along the top. The small bitmaps and their pixel buffers are made once and reused; nothing is allocated per frame.
 */
final class Scene {
    final Shaders.Palette palette = new Shaders.Palette();
    private RuntimeShader aurora, glass, liquid;
    private final Frost frost = new Frost();
    private final Paint auroraPaint = new Paint();
    private final Paint glassPaint = new Paint();
    private final Paint liquidPaint = new Paint();
    private final Paint flatFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flatRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallback = new Paint();
    private final Recording auroraNode = Recording.create("aurora");
    // The layer is drawn at a quarter size and scaled up: filtered, its soft shapes stay soft instead of stepping.
    private final Paint layerPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private int w = 1, h = 1, lw = 1, lh = 1;
    private float speed = 1, baseDim, dim, time;
    private boolean auroraDirty = true, imageFrost, imageGlass;
    private Bitmap frostImage, glassA, glassB;
    private BitmapShader glassShaderA;
    private final boolean withGlass;

    // --- Without AGSL: the glass drawn with bitmaps
    /** The photo's glass copy (480×270) box-averaged 8×, and its frost copy (192×108) 4×: 60×33 and 48×27. */
    private static final int SOFT = 8, SOFT_FROST = 4;
    private static final int SW = Backdrop.GW / SOFT, SH = Backdrop.GH / SOFT, SFW = Backdrop.FW / SOFT_FROST, SFH = Backdrop.FH / SOFT_FROST;
    private final Paint softPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix softMatrix = new Matrix();
    private final RectF sheenRect = new RectF();
    // Liquid Glass look (Home Settings > Liquid Glass) without shaders: what's behind seen through the whole glass a
    // little magnified (a lens, edge to edge, so the glass reads as one piece), the tint as opaque as Home Settings >
    // Glass Opacity says, and light along the top and bottom edges, as iOS 26/27 draws it.
    private static final float LENS = 1.06f;
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean liquidOn;
    private float clear = 0.4f;      // the tint's share with Liquid Glass (Prefs.glassOpacity / 100)
    private int liquidVersion = -1;
    private int[] softPxA, softPxB, softPxFrost;         // reused pixel buffers
    private Bitmap softA, softB, softFrost;               // reused small bitmaps
    private BitmapShader softShaderA, softShaderB, softShaderFrost;   // remade after each setPixels (a shader keeps the pixels as they were)
    private float glassMix, offX, offY;

    Scene() {
        this(true);
    }

    Scene(boolean withGlass) {
        this.withGlass = withGlass;
        try {
            aurora = new RuntimeShader(Shaders.AURORA);
            glass = new RuntimeShader(Shaders.GLASS);
            liquid = new RuntimeShader(Shaders.LIQUID);
            auroraPaint.setShader(aurora);
            glassPaint.setShader(glass);
            liquidPaint.setShader(liquid);
        } catch (RuntimeException | LinkageError e) {   // Android 8 to 12: no AGSL, flat look instead
            AppLog.w("shader unavailable, using gradient: " + e.getMessage());
            aurora = null;
            glass = null;
            liquid = null;
        }
        auroraNode.setUseCompositingLayer(true, layerPaint);
        flatRim.setStyle(Paint.Style.STROKE);
        flatRim.setColor(0x33FFFFFF);
        flatRim.setStrokeWidth(1.5f);
        if (glass == null) {
            sheenPaint.setStyle(Paint.Style.STROKE);
            sheenPaint.setStrokeWidth(1.5f);
        }
        edgePaint.setStyle(Paint.Style.STROKE);
    }

    /**
     * The tint's opacity with Liquid Glass at Prefs.glassOpacity: from none at 0% to half the usual tint at 50% (with
     * the blur, frosted glass), then up to fully solid at 100%.
     */
    private float liquidTint(float tintAlpha) {
        if (clear <= 0.5f) return tintAlpha * 0.5f * (clear * 2);
        float half = tintAlpha * 0.5f;
        return half + (1 - half) * ((clear - 0.5f) * 2);
    }

    /** The Liquid Glass setting, read again only when a setting changed (it's asked on every glass drawn). */
    private boolean liquidLook() {
        int v = Prefs.version;
        if (v != liquidVersion) {
            liquidVersion = v;
            try {
                liquidOn = Prefs.liquidGlass();
                clear = Prefs.glassOpacity() / 100f;
            } catch (RuntimeException e) {
                liquidOn = false;
            }
        }
        return liquidOn;
    }

    void setSize(int width, int height) {
        w = Math.max(1, width);
        h = Math.max(1, height);
        lw = Math.max(1, Math.round(w / 4f));
        lh = Math.max(1, Math.round(h / 4f));
        auroraNode.setPosition(0, 0, lw, lh);
        if (glass == null) {
            // The sheen fades over a fixed height from each glass's top edge, drawn with a translate: a local matrix
            // per glass would rebuild the native gradient on every draw on Android 8 to 12.
            sheenPaint.setShader(new android.graphics.LinearGradient(0, 0, 0, Math.max(1, h * 0.1f),
                    new int[] {0x66FFFFFF, 0x1AFFFFFF, 0x05FFFFFF}, new float[] {0, 0.45f, 1}, Shader.TileMode.CLAMP));
        }
        if (aurora != null) {
            aurora.setFloatUniform("res", w, h);
            aurora.setFloatUniform("layer", lw, lh);
            setFrostScale();
            if (imageGlass) liquid.setFloatUniform("imageScale", (float) Backdrop.GW / w, (float) Backdrop.GH / h);
        }
        push();
    }

    /** speed: 1 on the home screen, less on the screensaver; dim: how much to darken (0 to 1). */
    void setMotion(float speed, float dim) {
        this.speed = speed;
        baseDim = dim;
        push();
    }

    /** Call after changing `palette`. Bright palettes are dimmed a little so white text stays readable. */
    void applyPalette() {
        push();
        if (aurora == null) fallback.setShader(Ui.gradient(h, palette.color(1), palette.color(0)));
    }

    private void push() {
        dim = Math.min(0.6f, baseDim + Math.max(0, Math.min(0.22f, (palette.brightest() - 0.45f) * 0.5f)));
        if (aurora == null) return;
        aurora.setFloatUniform("speed", speed);
        aurora.setFloatUniform("dim", dim);
        palette.apply(aurora);
        advance(time);
    }

    /** Moves the aurora to `seconds`: redraws the layer on the next draw, recomputes the glass's frosted aurora now. */
    void advance(float seconds) {
        time = seconds;
        if (aurora == null) return;
        aurora.setFloatUniform("t", seconds);
        if (withGlass && (!imageFrost || !imageGlass)) {
            BitmapShader s = frost.render(seconds, speed, dim, palette.c, (float) w / h);
            if (!imageFrost) glass.setInputShader("frost", s);
            if (!imageGlass) {
                liquid.setInputShader("imageA", s);
                liquid.setInputShader("imageB", s);
                liquid.setFloatUniform("mixB", 0);
                liquid.setFloatUniform("imageScale", (float) Frost.W / w, (float) Frost.H / h);
            }
        }
        auroraDirty = true;
    }

    /** The liquid glass now shows this photo (Backdrop.GW × GH, slightly blurred). */
    void setGlassImage(int[] pixels) {
        setGlassImages(pixels, null);
    }

    /** Photo transition: both photos in the glass, blended by setGlassMix (0 = the first one). */
    void setGlassImages(int[] from, int[] to) {
        imageGlass = true;
        glassMix = 0;
        if (liquid == null) {           // no AGSL (Android 8 to 12): the bitmaps path reads small soft copies instead
            if (softPxA == null) softPxA = new int[SW * SH];
            if (softA == null) softA = Bitmap.createBitmap(SW, SH, Bitmap.Config.ARGB_8888);
            softShaderA = soften(from, Backdrop.GW, SOFT, SW, SH, softPxA, softA);
            if (to != null) {
                if (softPxB == null) softPxB = new int[SW * SH];
                if (softB == null) softB = Bitmap.createBitmap(SW, SH, Bitmap.Config.ARGB_8888);
                softShaderB = soften(to, Backdrop.GW, SOFT, SW, SH, softPxB, softB);
            } else {
                softShaderB = null;
            }
            return;
        }
        glassA = fill(glassA, from);
        if (to != null) glassB = fill(glassB, to);
        glassShaderA = linear(glassA);
        liquid.setInputShader("imageA", glassShaderA);
        liquid.setInputShader("imageB", to != null ? linear(glassB) : glassShaderA);
        liquid.setFloatUniform("mixB", 0);
        liquid.setFloatUniform("imageScale", (float) Backdrop.GW / w, (float) Backdrop.GH / h);
    }

    void setGlassMix(float t) {
        glassMix = Math.max(0, Math.min(1, t));
        if (liquid != null) liquid.setFloatUniform("mixB", glassMix);
    }

    /** The liquid glass goes back to the frosted aurora. */
    void clearGlass() {
        if (!imageGlass) return;
        imageGlass = false;
        advance(time);
    }

    private static Bitmap fill(Bitmap b, int[] pixels) {
        if (b == null) b = Bitmap.createBitmap(Backdrop.GW, Backdrop.GH, Bitmap.Config.ARGB_8888);
        b.setPixels(pixels, 0, Backdrop.GW, 0, 0, Backdrop.GW, Backdrop.GH);
        return b;
    }

    private static BitmapShader linear(Bitmap b) {
        BitmapShader s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        s.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        return s;
    }

    /**
     * Box-averages `src` (stride `srcW`) by `f` on each side into `px` (`w` × `h`) and `into`, and returns a shader
     * over it (made again each time: a BitmapShader keeps the pixels as they were when it was created). Scaled up on
     * screen with bilinear filtering, the small copy reads as a wide blur. ~20k to 130k pixel reads: well under a
     * millisecond, so it can run on every step of a photo fade.
     */
    private static BitmapShader soften(int[] src, int srcW, int f, int w, int h, int[] px, Bitmap into) {
        int n = f * f;
        for (int y = 0; y < h; y++) {
            int rowBase = y * f * srcW;
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, base = rowBase + x * f;
                for (int j = 0; j < f; j++) {
                    int i = base + j * srcW;
                    for (int k = 0; k < f; k++) {
                        int c = src[i + k];
                        r += (c >> 16) & 0xFF;
                        g += (c >> 8) & 0xFF;
                        b += c & 0xFF;
                    }
                }
                px[y * w + x] = 0xFF000000 | ((r / n) << 16) | ((g / n) << 8) | (b / n);
            }
        }
        into.setPixels(px, 0, w, 0, 0, w, h);
        return Frost.filter(new BitmapShader(into, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP), BitmapShader.FILTER_MODE_LINEAR);
    }

    /**
     * Liquid Glass in rectangle `r` (screen coordinates). band and refraction in px (the thick rim and how much it
     * bends the image), specular = rim highlight, alpha = opacity of the whole glass.
     */
    void liquid(Canvas c, RectF r, float radius, int tint, float tintAlpha, float lift, float band, float refraction,
                float specular, float alpha) {
        if (alpha <= 0.004f) return;
        if (liquid == null) {
            if (imageGlass && softShaderA != null) {
                // Mapped by what the copy covers: 270 / 8 = 33.75 rows, of which the bitmap holds 33.
                bitmapGlass(c, r, radius, softShaderA, Backdrop.GW / (float) SOFT, Backdrop.GH / (float) SOFT, softShaderB,
                        glassMix, tint, Math.max(0.5f, tintAlpha), lift, 1, specular, alpha);
            } else {
                glass(c, r, radius, tint, Math.max(0.5f, tintAlpha), 0, 0, lift, 1, alpha);
            }
            return;
        }
        liquid.setFloatUniform("center", r.centerX(), r.centerY());
        liquid.setFloatUniform("halfSize", r.width() / 2, r.height() / 2);
        liquid.setFloatUniform("radius", Math.min(radius, Math.min(r.width(), r.height()) / 2));
        liquid.setFloatUniform("tint", Color.red(tint) / 255f, Color.green(tint) / 255f, Color.blue(tint) / 255f, tintAlpha);
        liquid.setFloatUniform("lift", lift);
        liquid.setFloatUniform("band", Math.max(1, band));
        liquid.setFloatUniform("refraction", refraction);
        liquid.setFloatUniform("specular", specular);
        liquidPaint.setAlpha(Math.round(255 * Math.min(1, alpha)));
        c.drawRect(r.left - 1, r.top - 1, r.right + 1, r.bottom + 1, liquidPaint);
        liquidPaint.setAlpha(255);
    }

    /** The glass now reads the blurred background image (Backdrop.FW × FH, ARGB). */
    void setFrost(int[] pixels) {
        imageFrost = true;
        if (glass == null) {            // as above: a small soft copy for the bitmaps path (also mid-fade, every step)
            if (softPxFrost == null) softPxFrost = new int[SFW * SFH];
            if (softFrost == null) softFrost = Bitmap.createBitmap(SFW, SFH, Bitmap.Config.ARGB_8888);
            softShaderFrost = soften(pixels, Backdrop.FW, SOFT_FROST, SFW, SFH, softPxFrost, softFrost);
            return;
        }
        if (frostImage == null) frostImage = Bitmap.createBitmap(Backdrop.FW, Backdrop.FH, Bitmap.Config.ARGB_8888);
        frostImage.setPixels(pixels, 0, Backdrop.FW, 0, 0, Backdrop.FW, Backdrop.FH);
        BitmapShader s = new BitmapShader(frostImage, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        s.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        glass.setInputShader("frost", s);
        setFrostScale();
    }

    /** Back to the frosted aurora. */
    void clearFrost() {
        if (!imageFrost) return;
        imageFrost = false;
        setFrostScale();
        advance(time);
    }

    /** True where the glass is drawn by shaders (Android 13+); without them a plain color needs no image pass. */
    boolean shaded() {
        return glass != null;
    }

    /** The current blurred image (so the bottom drawer can blur the background), or null with the aurora. */
    Bitmap frostImage() {
        return imageFrost ? frostImage : null;
    }

    /** Offset (px) of the layer that will draw glass, if it was moved on screen without being redrawn. */
    void setOffset(float x, float y) {
        offX = x;
        offY = y;
        if (glass != null) glass.setFloatUniform("offset", x, y);
        if (liquid != null) liquid.setFloatUniform("offset", x, y);
    }

    private void setFrostScale() {
        if (glass == null) return;
        if (imageFrost) glass.setFloatUniform("frostScale", (float) Backdrop.FW / w, (float) Backdrop.FH / h);
        else glass.setFloatUniform("frostScale", (float) Frost.W / w, (float) Frost.H / h);
    }

    void drawBackground(Canvas c) {
        if (aurora == null) {
            if (fallback.getShader() == null) applyPalette();
            c.drawRect(0, 0, w, h, fallback);
            return;
        }
        if (auroraDirty) {
            Canvas rc = auroraNode.beginRecording(lw, lh);
            try {
                rc.drawPaint(auroraPaint);
            } finally {
                auroraNode.endRecording();
            }
            auroraDirty = false;
        }
        c.save();
        c.scale((float) w / lw, (float) h / lh);
        auroraNode.draw(c);
        c.restore();
    }

    /**
     * Glass in rectangle `r` (screen coordinates, no canvas transform: the shader uses the real position).
     * body = 1: full glass; body = 0: just the light rim, on top of something already drawn.
     */
    void glass(Canvas c, RectF r, float radius, int tint, float tintAlpha, int glow, float glowAlpha, float lift, float body) {
        glass(c, r, radius, tint, tintAlpha, glow, glowAlpha, lift, body, 1);
    }

    /** Same, with an opacity (0 to 1) for the whole glass. */
    void glass(Canvas c, RectF r, float radius, int tint, float tintAlpha, int glow, float glowAlpha, float lift, float body, float alpha) {
        if (alpha <= 0.004f) return;
        boolean look = liquidLook();
        if (glass == null) {
            if (imageFrost && softShaderFrost != null) {
                bitmapGlass(c, r, radius, softShaderFrost, Backdrop.FW / (float) SOFT_FROST, Backdrop.FH / (float) SOFT_FROST, null, 0,
                        tint, Math.max(0.35f, tintAlpha), lift, body, 1, alpha);
                return;
            }
            if (body > 0) {
                // Nothing behind to blur: the opacity is the tint's own, from clear (0%) to solid (100%).
                flatFill.setColor(Ui.alpha(tint | 0xFF000000, (look ? clear : Math.max(0.35f, tintAlpha)) * alpha));
                c.drawRoundRect(r, radius, radius, flatFill);
            }
            if (look) liquidEdges(c, r, Math.min(radius, Math.min(r.width(), r.height()) / 2), alpha);
            else c.drawRoundRect(r, radius, radius, flatRim);
            return;
        }
        if (look && body > 0 && liquid != null) {   // Android 13+: the real Liquid Glass shader for these too
            float inner = Math.min(r.width(), r.height()) / 2;
            liquid(c, r, radius, tint, tintAlpha, lift, Math.min(18, inner * 0.4f), 10, 1, alpha);
            return;
        }
        float hw = r.width() / 2, hh = r.height() / 2, inner = Math.min(hw, hh);
        glass.setFloatUniform("center", r.centerX(), r.centerY());
        glass.setFloatUniform("halfSize", hw, hh);
        glass.setFloatUniform("invHalf", 1 / Math.max(hw, 1), 1 / Math.max(hh, 1));
        glass.setFloatUniform("radius", radius);
        glass.setFloatUniform("top", r.top);
        glass.setFloatUniform("depth", 1 / Math.max(inner * 0.6f, 1), Math.min(24, inner * 0.5f), 1 / Math.max(inner * 0.9f, 1), 1 / Math.max(r.height(), 1));
        glass.setFloatUniform("tint", Color.red(tint) / 255f, Color.green(tint) / 255f, Color.blue(tint) / 255f, tintAlpha);
        glass.setFloatUniform("glow", Color.red(glow) / 255f, Color.green(glow) / 255f, Color.blue(glow) / 255f, glowAlpha);
        glass.setFloatUniform("lift", lift);
        glass.setFloatUniform("body", body);
        glassPaint.setAlpha(Math.round(255 * Math.min(1, alpha)));
        c.drawRect(r.left - 1, r.top - 1, r.right + 1, r.bottom + 1, glassPaint);
        glassPaint.setAlpha(255);
    }

    /**
     * The glass without shaders: the soft copy `a` (`aw` × `ah`; blended with `b` by `mix` during a photo change)
     * stretched to the screen and drawn through the rounded rectangle, minus the layer's offset, so the glass shows
     * what is really behind it; then the same tint as the flat fill, a faint lift, the rim and a sheen on the top
     * edge. The paints and matrices are reused: nothing is allocated here.
     */
    private void bitmapGlass(Canvas c, RectF r, float radius, BitmapShader a, float aw, float ah, BitmapShader b, float mix,
                             int tint, float tintAlpha, float lift, float body, float specular, float alpha) {
        radius = Math.min(radius, Math.min(r.width(), r.height()) / 2);
        boolean look = liquidLook();
        if (body > 0) {
            float lens = look ? LENS : 1;
            // Liquid Glass: the opacity goes all the way, clear → frosted → solid. 0 to 50%: the blurred copy fades in
            // over the sharp background (at 0, only the light on the edges); 50 to 100%: the tint rises to fully solid.
            float frosted = look ? Math.min(1, clear * 2) : 1;
            if (frosted > 0.004f) {
                drawThrough(c, r, radius, a, aw, ah, alpha * body * frosted, lens);
                if (b != null && mix > 0.004f) drawThrough(c, r, radius, b, aw, ah, alpha * body * mix * frosted, lens);
            }
            // The tint and the lift in one pass (fill rate is what this GPU runs out of): the lift pulls the tint a
            // little toward white instead of a second full-area fill.
            int tinted = lift > 0.001f ? blend(tint | 0xFF000000, 0xFFFFFFFF, Math.min(0.25f, lift * 2)) : tint | 0xFF000000;
            flatFill.setColor(Ui.alpha(tinted, (look ? liquidTint(tintAlpha) : tintAlpha) * alpha * body));
            c.drawRoundRect(r, radius, radius, flatFill);
        }
        if (look) {
            liquidEdges(c, r, radius, alpha);
            return;
        }
        flatRim.setAlpha(Math.round(0x33 * alpha));
        c.drawRoundRect(r, radius, radius, flatRim);
        flatRim.setAlpha(0x33);
        if (specular > 0.001f) {
            sheenPaint.setAlpha(Math.round(255 * Math.min(1, specular) * alpha));
            c.save();
            c.translate(0, r.top);
            sheenRect.set(r.left, 0, r.right, r.height());
            c.drawRoundRect(sheenRect, radius, radius, sheenPaint);
            c.restore();
        }
    }

    private static int blend(int a, int b, float t) {
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /**
     * Light on the edges: a fine bright rim all around, stronger along the top (where the light comes from) and again
     * along the bottom (its reflection), fading toward the sides.
     */
    private void liquidEdges(Canvas c, RectF r, float radius, float alpha) {
        float stroke = Math.max(1.5f, Math.min(r.width(), r.height()) * 0.018f);
        edgePaint.setStrokeWidth(stroke);
        edgePaint.setColor(Ui.alpha(0xFFFFFFFF, 0.28f * alpha));
        sheenRect.set(r.left + stroke / 2, r.top + stroke / 2, r.right - stroke / 2, r.bottom - stroke / 2);
        c.drawRoundRect(sheenRect, radius, radius, edgePaint);
        if (sheenPaint.getShader() == null) return;   // the gradient is made with the size (Android 8 to 12 only)
        sheenPaint.setStrokeWidth(stroke * 1.6f);
        sheenPaint.setAlpha(Math.round(255 * Math.min(1, alpha)));
        c.save();
        c.translate(0, r.top);
        sheenRect.set(r.left, 0, r.right, r.height());
        c.drawRoundRect(sheenRect, radius, radius, sheenPaint);
        c.restore();
        sheenPaint.setAlpha(Math.round(255 * 0.6f * Math.min(1, alpha)));
        c.save();
        c.translate(0, r.bottom);
        c.scale(1, -1);
        c.drawRoundRect(sheenRect, radius, radius, sheenPaint);
        c.restore();
        sheenPaint.setStrokeWidth(1.5f);
    }

    /** `shader` (covering `bw` × `bh` of its bitmap's scale) stretched over the screen, inside the rounded rectangle. */
    private void drawThrough(Canvas c, RectF r, float radius, BitmapShader shader, float bw, float bh, float alpha, float lens) {
        softMatrix.setScale(w / bw, h / bh);
        softMatrix.postTranslate(-offX, -offY);
        // Liquid Glass: magnified around the glass's own center, edge to edge (it bends what's behind it, as a lens).
        if (lens != 1) softMatrix.postScale(lens, lens, r.centerX(), r.centerY());
        shader.setLocalMatrix(softMatrix);
        softPaint.setShader(shader);
        softPaint.setAlpha(Math.round(255 * Math.max(0, Math.min(1, alpha))));
        c.drawRoundRect(r, radius, radius, softPaint);
        softPaint.setShader(null);
    }
}
