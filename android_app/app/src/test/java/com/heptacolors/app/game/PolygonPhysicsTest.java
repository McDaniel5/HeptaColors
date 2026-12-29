package com.heptacolors.app.game;

import org.junit.Test;
import static org.junit.Assert.*;

public class PolygonPhysicsTest {

    @Test
    public void testInertiaMatchesFormula() {
        float inertia = PolygonPhysics.computeInertia(22f, 7);
        assertTrue(inertia > 150f && inertia < 260f);
    }

    @Test
    public void testScoreCalculations() {
        assertEquals(120, PolygonPhysics.calculateZenScore(60));
        assertEquals(0, PolygonPhysics.calculateZenScore(-5));
        assertEquals(150, PolygonPhysics.calculateArcadeScore(10, 50));
    }

    @Test
    public void testLevelIdMappings() {
        assertEquals(1, PolygonPhysics.zenLevelId(3));
        assertEquals(5, PolygonPhysics.zenLevelId(7));
        assertEquals(7, PolygonPhysics.zenLevelId(9));
        assertEquals(8, PolygonPhysics.arcadeLevelId(7));
        assertEquals(9, PolygonPhysics.arcadeLevelId(5));
        assertEquals(10, PolygonPhysics.arcadeLevelId(3));
    }
}
