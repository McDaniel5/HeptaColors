package com.heptacolors.app.game;

/**
 * Pure Java rigid-body polygon physics matching McDaniel5/HeptaColors,
 * including per-wall hazard contact bitmask and elastic player-vs-player collision.
 */
public final class PolygonPhysics {

    public static class BodyState {
        public float x;
        public float y;
        public float prevX;
        public float prevY;
        public float vx;
        public float vy;
        public float radius;
        public int numSides;
        public float angle;
        public float angularVelocity;
        public float restitution;
        public float friction;
        public float maxSpeed;
        public int lives;
    }

    public static class WallHitResult {
        public float verticalImpact;
        public float horizontalImpact;
        public boolean hitVerticalHazard;
        public boolean hitHorizontalHazard;
        /** Bitmask of walls actively contacted on a hazard wall: 1=left, 2=right, 4=top, 8=bottom. */
        public int hazardWallMask;
    }

    private PolygonPhysics() {}

    public static float computeInertia(float radius, int numSides) {
        double sinTerm = Math.sin(Math.PI / numSides);
        return (float) (0.5 * radius * radius * (1.0 - (2.0 / 3.0) * sinTerm * sinTerm));
    }

    public static void fillPolygonVertices(float cx, float cy, float radius, int sides, float angle, float[] outXY) {
        double step = (2.0 * Math.PI) / sides;
        for (int i = 0; i < sides; i++) {
            double a = angle + i * step;
            outXY[i * 2] = (float) (cx + radius * Math.cos(a));
            outXY[i * 2 + 1] = (float) (cy + radius * Math.sin(a));
        }
    }

    public static void clampVelocity(BodyState b) {
        float speed = (float) Math.hypot(b.vx, b.vy);
        if (speed > b.maxSpeed && speed > 0f) {
            float scale = b.maxSpeed / speed;
            b.vx *= scale;
            b.vy *= scale;
        }
    }

    /**
     * Resolves rigid-body polygon-vs-wall bounce against the full-screen bounds [0..width, 0..height].
     * Hazard wall contact is recorded immediately on penetration (before the vn >= 0 skip) so
     * grazing, spinning, or consecutive red-wall touches never fail to register.
     */
    public static WallHitResult resolveWallCollisions(
            BodyState b,
            float width,
            float height,
            boolean hazardActive,
            String hazardType
    ) {
        WallHitResult result = new WallHitResult();
        float inertia = Math.max(1f, computeInertia(b.radius, b.numSides));
        float[] pts = new float[b.numSides * 2];

        // 0: left (nx=1,ny=0), 1: right (nx=-1,ny=0), 2: top (nx=0,ny=1), 3: bottom (nx=0,ny=-1)
        float[] nxList = {1f, -1f, 0f, 0f};
        float[] nyList = {0f, 0f, 1f, -1f};
        boolean[] verticalList = {true, true, false, false};

        for (int wi = 0; wi < 4; wi++) {
            fillPolygonVertices(b.x, b.y, b.radius, b.numSides, b.angle, pts);
            float maxDepth = 0f;
            for (int i = 0; i < b.numSides; i++) {
                float px = pts[i * 2];
                float py = pts[i * 2 + 1];
                float depth = wallDepth(wi, px, py, width, height);
                if (depth > maxDepth) maxDepth = depth;
            }
            if (maxDepth <= 0f) continue;

            // Record red-wall hazard contact even if vertex grazed while vn >= 0
            if (hazardActive) {
                if (verticalList[wi] && ("vertical".equals(hazardType) || "all".equals(hazardType))) {
                    result.hitVerticalHazard = true;
                    result.hazardWallMask |= (1 << wi);
                } else if (!verticalList[wi] && ("horizontal".equals(hazardType) || "all".equals(hazardType))) {
                    result.hitHorizontalHazard = true;
                    result.hazardWallMask |= (1 << wi);
                }
            }

            float cx = 0f, cy = 0f;
            int count = 0;
            for (int i = 0; i < b.numSides; i++) {
                float px = pts[i * 2];
                float py = pts[i * 2 + 1];
                if (wallDepth(wi, px, py, width, height) > maxDepth - 1f) {
                    cx += px;
                    cy += py;
                    count++;
                }
            }
            if (count == 0) continue;

            float nx = nxList[wi];
            float ny = nyList[wi];
            float rx = (cx / count) - b.x;
            float ry = (cy / count) - b.y;

            b.x += nx * maxDepth;
            b.y += ny * maxDepth;

            float cvx = b.vx - b.angularVelocity * ry;
            float cvy = b.vy + b.angularVelocity * rx;
            float vn = cvx * nx + cvy * ny;
            if (vn >= 0f) continue;

            float rn = rx * ny - ry * nx;
            float j = -(1f + b.restitution) * vn / (1f + (rn * rn) / inertia);
            b.vx += j * nx;
            b.vy += j * ny;
            b.angularVelocity += (rn * j) / inertia;

            float tx = -ny;
            float ty = nx;
            float cvx2 = b.vx - b.angularVelocity * ry;
            float cvy2 = b.vy + b.angularVelocity * rx;
            float vt = cvx2 * tx + cvy2 * ty;
            float rt = rx * ty - ry * tx;
            float jt = -vt / (1f + (rt * rt) / inertia);
            float limit = b.friction * j;
            if (jt < -limit) jt = -limit;
            if (jt > limit) jt = limit;

            b.vx += jt * tx;
            b.vy += jt * ty;
            b.angularVelocity += (rt * jt) / inertia;

            if (verticalList[wi]) {
                result.verticalImpact = Math.max(result.verticalImpact, -vn);
            } else {
                result.horizontalImpact = Math.max(result.horizontalImpact, -vn);
            }
        }
        return result;
    }

    /**
     * Resolves elastic collision between two competitive shapes on the same arena layer.
     * Returns the normal impact speed (> 0 if a collision occurred, 0 otherwise).
     */
    public static float resolveBodyCollision(BodyState a, BodyState b) {
        float dx = b.x - a.x;
        float dy = b.y - a.y;
        float dist = (float) Math.hypot(dx, dy);
        // Effective collision radius slightly inside circumradius for fair regular-polygon hits
        float minDist = (a.radius + b.radius) * 0.92f;
        if (dist >= minDist) return 0f;

        float nx, ny;
        if (dist > 0.0001f) {
            nx = dx / dist;
            ny = dy / dist;
        } else {
            nx = 1f;
            ny = 0f;
            dist = 0f;
        }

        float overlap = minDist - dist;
        float halfSep = overlap * 0.5f;
        a.x -= nx * halfSep;
        a.y -= ny * halfSep;
        b.x += nx * halfSep;
        b.y += ny * halfSep;

        float rvx = b.vx - a.vx;
        float rvy = b.vy - a.vy;
        float velAlongNormal = rvx * nx + rvy * ny;
        if (velAlongNormal > 0f) return 0f;

        float massA = Math.max(1f, a.radius * a.radius);
        float massB = Math.max(1f, b.radius * b.radius);
        float invMassA = 1f / massA;
        float invMassB = 1f / massB;

        float e = Math.min(a.restitution, b.restitution);
        float j = -(1f + e) * velAlongNormal / (invMassA + invMassB);
        float impulseX = j * nx;
        float impulseY = j * ny;

        a.vx -= impulseX * invMassA;
        a.vy -= impulseY * invMassA;
        b.vx += impulseX * invMassB;
        b.vy += impulseY * invMassB;

        // Tangential friction spin transfer
        float tx = -ny;
        float ty = nx;
        float vt = rvx * tx + rvy * ty;
        float inertiaA = Math.max(1f, computeInertia(a.radius, a.numSides));
        float inertiaB = Math.max(1f, computeInertia(b.radius, b.numSides));
        float jt = -vt / (invMassA + invMassB);
        float mu = (a.friction + b.friction) * 0.5f;
        float maxJt = mu * j;
        if (jt < -maxJt) jt = -maxJt;
        if (jt > maxJt) jt = maxJt;

        a.vx -= jt * tx * invMassA;
        a.vy -= jt * ty * invMassA;
        b.vx += jt * tx * invMassB;
        b.vy += jt * ty * invMassB;

        a.angularVelocity = Math.max(-0.4f, Math.min(0.4f, a.angularVelocity - (a.radius * jt) / (inertiaA * massA) * 0.5f));
        b.angularVelocity = Math.max(-0.4f, Math.min(0.4f, b.angularVelocity + (b.radius * jt) / (inertiaB * massB) * 0.5f));

        clampVelocity(a);
        clampVelocity(b);
        return -velAlongNormal;
    }

    private static float wallDepth(int wallIndex, float px, float py, float width, float height) {
        switch (wallIndex) {
            case 0: return -px;
            case 1: return px - width;
            case 2: return -py;
            default: return py - height;
        }
    }

    public static int calculateZenScore(int timeLeftSec) {
        return Math.max(0, timeLeftSec * 2);
    }

    public static int calculateArcadeScore(int livesRemaining, int timeLeftSec) {
        return Math.max(0, livesRemaining * 5 + timeLeftSec * 2);
    }

    public static int zenLevelId(int numSides) {
        return Math.max(1, Math.min(7, numSides - 2));
    }

    public static int arcadeLevelId(int numSides) {
        if (numSides == 7) return 8;
        if (numSides == 5) return 9;
        return 10;
    }
}
