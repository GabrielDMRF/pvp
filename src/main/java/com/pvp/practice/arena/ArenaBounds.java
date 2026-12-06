package com.pvp.practice.arena;

public record ArenaBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    public ArenaBounds {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Arena bounds must be normalized");
        }
    }

    public static ArenaBounds between(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new ArenaBounds(
                Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
    }

    public long blockCount() {
        return Math.multiplyExact(
                Math.multiplyExact((long) maxX - minX + 1, (long) maxY - minY + 1),
                (long) maxZ - minZ + 1);
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }
}
