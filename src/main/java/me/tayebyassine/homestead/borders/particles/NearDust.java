package me.tayebyassine.homestead.borders.particles;

import org.bukkit.Location;
import org.bukkit.Particle.DustOptions;

/**
 * Border dust right beside the viewer. A dot looks as wide as its size over its distance, so with the default
 * {@code dust-size: 3.0} the dots next to a player standing on a border filled the screen as big squares. Inside
 * {@link #NEAR} blocks of the eyes a dot is drawn smaller in step with its distance, so none looks wider than a dot
 * {@link #NEAR} blocks away; it never goes below {@link #MIN_SIZE}. Dots farther away keep the configured size.
 */
final class NearDust {
    /** Blocks from the eyes inside which dots are drawn smaller. */
    static final double NEAR = 3.0;
    /** The smallest size a near dot gets, so a dot at the eyes still shows. */
    static final float MIN_SIZE = 0.4f;

    private NearDust() {
    }

    /** The size to draw a dot of the configured {@code size} at {@code distanceSquared} blocks² from the eyes. */
    static float size(double distanceSquared, float size) {
        if (!(distanceSquared < NEAR * NEAR)) return size;
        float near = (float) (size * Math.sqrt(distanceSquared) / NEAR);
        return Math.min(size, Math.max(MIN_SIZE, near));
    }

    /** {@code far} itself when the dot at (x, y, z) is far enough from {@code eyes}, else the same colour at the smaller size. */
    static DustOptions at(Location eyes, double x, double y, double z, DustOptions far) {
        double dx = x - eyes.getX(), dy = y - eyes.getY(), dz = z - eyes.getZ();
        float s = size(dx * dx + dy * dy + dz * dz, far.getSize());
        return s == far.getSize() ? far : new DustOptions(far.getColor(), s);
    }
}
