class ArcadeLevel1 extends ArcadeGame {
    constructor(canvas) {
        super(canvas, {
            numSides: 7,            // Heptagon
            hasGreenDot: true,      // Green dot bonus active
            fourWallHazard: false   // Alternating horizontal/vertical single wall hazard
        });
    }
}

class ArcadeLevel2 extends ArcadeGame {
    constructor(canvas) {
        super(canvas, {
            numSides: 5,            // Pentagon
            hasGreenDot: true,      // Green dot bonus active
            fourWallHazard: true    // All four red walls hazard simultaneously
        });
    }
}

class ArcadeLevel3 extends ArcadeGame {
    constructor(canvas) {
        super(canvas, {
            numSides: 3,            // Triangle
            hasGreenDot: false,     // No green dot bonus
            fourWallHazard: true    // All four red walls hazard simultaneously
        });
    }
}