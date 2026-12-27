package io.rustics.gram;

import java.util.Random;

/** Offline simulation in a 1000 by 1000 logical playfield. Times are milliseconds. */
final class RustyRound {
    static final int WIDTH = 1000, HEIGHT = 1000, PLAYER_Y = 900;
    static final int PLAYER_HALF_WIDTH = 65, TOKEN_RADIUS = 18;
    private static final int STEP_MS = 10, MAX_TOKENS = 12;
    private final Random random;
    private final float[] tokenX = new float[MAX_TOKENS], tokenY = new float[MAX_TOKENS];
    private final boolean[] reset = new boolean[MAX_TOKENS];
    private float playerX = WIDTH / 2f, targetX = WIDTH / 2f;
    private int meter = 1000, score, level = 1, count, remainder, ticks;
    private int spawnIn = 25, untilReset;
    private boolean paused, ended;

    RustyRound(long seed) {
        random = new Random(seed);
        untilReset = 9 + random.nextInt(4);
    }

    void setTargetX(float x) {
        if (!Float.isNaN(x)) targetX = Math.max(PLAYER_HALF_WIDTH,
                Math.min(WIDTH - PLAYER_HALF_WIDTH, x));
    }

    void setPaused(boolean value) {
        if (ended) return;
        if (paused != value) remainder = 0;
        paused = value;
    }

    /** Limits a stalled frame so resuming the app cannot advance the round abruptly. */
    void advance(long elapsedMillis) {
        if (paused || ended || elapsedMillis <= 0) return;
        remainder += (int) Math.min(250, elapsedMillis);
        while (remainder >= STEP_MS && !ended) {
            remainder -= STEP_MS;
            step();
        }
    }

    private void step() {
        ticks++;
        level = Math.min(8, 1 + ticks / 1500);
        float delta = targetX - playerX;
        playerX += Math.max(-12f, Math.min(12f, delta));

        // Drain half a meter unit per tick. Misses also cost meter.
        if ((ticks & 1) == 0) meter--;
        for (int i = 0; i < count;) {
            tokenY[i] += 5 + (level - 1) * 0.75f;
            if (tokenY[i] < PLAYER_Y) {
                i++;
                continue;
            }
            if (Math.abs(tokenX[i] - playerX) <= PLAYER_HALF_WIDTH + TOKEN_RADIUS) {
                if (reset[i]) {
                    meter = 1000;
                    score += 25;
                } else {
                    meter = Math.min(1000, meter + 35);
                    score += 10 + 2 * (level - 1);
                }
            } else {
                meter -= 45;
            }
            removeToken(i);
        }
        if (meter <= 0) {
            meter = 0;
            ended = true;
            return;
        }
        if (--spawnIn <= 0) {
            if (count < MAX_TOKENS) {
                tokenX[count] = PLAYER_HALF_WIDTH + random.nextInt(WIDTH - 2 * PLAYER_HALF_WIDTH + 1);
                tokenY[count] = 0;
                reset[count] = --untilReset == 0;
                if (reset[count]) untilReset = 9 + random.nextInt(4);
                count++;
            }
            spawnIn = Math.max(40, 85 - (level - 1) * 7);
        }
    }

    private void removeToken(int index) {
        int remaining = --count - index;
        if (remaining > 0) {
            System.arraycopy(tokenX, index + 1, tokenX, index, remaining);
            System.arraycopy(tokenY, index + 1, tokenY, index, remaining);
            System.arraycopy(reset, index + 1, reset, index, remaining);
        }
    }

    private void checkIndex(int index) {
        if (index < 0 || index >= count) throw new IndexOutOfBoundsException();
    }

    float getPlayerX() { return playerX; }
    int getMeter() { return meter; }
    int getScore() { return score; }
    int getLevel() { return level; }
    boolean isPaused() { return paused; }
    boolean isEnded() { return ended; }
    int getTokenCount() { return count; }
    float getTokenX(int index) { checkIndex(index); return tokenX[index]; }
    float getTokenY(int index) { checkIndex(index); return tokenY[index]; }
    boolean isReset(int index) { checkIndex(index); return reset[index]; }
}
