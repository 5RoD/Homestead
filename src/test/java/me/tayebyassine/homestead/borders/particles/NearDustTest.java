package me.tayebyassine.homestead.borders.particles;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle.DustOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NearDustTest {
    private static final float DEFAULT = 3.0f;   // regions.yml dust-size

    @Test
    void farDotsKeepTheirSizeAndOptions() {
        DustOptions far = new DustOptions(Color.RED, DEFAULT);
        Location eyes = new Location(null, 0, 65.62, 0);
        assertSame(far, NearDust.at(eyes, 3.0, 65.62, 0, far), "exactly NEAR away");
        assertSame(far, NearDust.at(eyes, 10.5, 65, 8.5, far));
        assertEquals(DEFAULT, NearDust.size(9.0, DEFAULT));
        assertEquals(DEFAULT, NearDust.size(400, DEFAULT));
    }

    @Test
    void nearDotsShrinkWithTheirDistance() {
        assertEquals(1.5f, NearDust.size(1.5 * 1.5, DEFAULT), 1e-6);
        assertEquals(1.0f, NearDust.size(1.0, DEFAULT), 1e-6);
        assertEquals(2.0f, NearDust.size(4.0, DEFAULT), 1e-6);
    }

    @Test
    void noNearDotLooksWiderThanOneAtNear() {
        // a dot looks as wide as size / distance; the dot NEAR away is the yardstick
        double widest = DEFAULT / NearDust.NEAR;
        for (double d = NearDust.MIN_SIZE * NearDust.NEAR / DEFAULT; d < 6; d += 0.01)
            assertTrue(NearDust.size(d * d, DEFAULT) / d <= widest + 1e-6, "at " + d);
    }

    @Test
    void aDotAtTheEyesStillShows() {
        assertEquals(NearDust.MIN_SIZE, NearDust.size(0, DEFAULT));
        assertEquals(NearDust.MIN_SIZE, NearDust.size(0.01, DEFAULT));
    }

    @Test
    void neverLargerThanConfigured() {
        for (float size : new float[] {0.1f, 0.3f, 0.5f, 1f, 2f, 4f})
            for (double d = 0; d < 5; d += 0.05)
                assertTrue(NearDust.size(d * d, size) <= size, size + " at " + d);
        assertEquals(0.3f, NearDust.size(0, 0.3f), "a configured size below the floor stays");
    }

    @Test
    void theStandingCaseKeepsTheColour() {
        // a player on a chunk line: the dot beside the feet at y+1 is about 0.8 blocks from the eyes
        DustOptions far = new DustOptions(Color.fromRGB(0x4CAF50), DEFAULT);
        Location eyes = new Location(null, 16.2, 65.62, 40.5);
        DustOptions near = NearDust.at(eyes, 16.5, 65, 40.5, far);
        assertNotSame(far, near);
        assertEquals(far.getColor(), near.getColor());
        assertTrue(near.getSize() < 1.0f, "was " + near.getSize());
    }
}
